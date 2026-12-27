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

import com.alibaba.compileflow.engine.preflight.ProcessPreflightGraph;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightGraph.Call;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightGraph.Definition;
import com.alibaba.compileflow.examples.runner.ContractReport.Verdict;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import tools.jackson.databind.JsonNode;

/**
 * Stable local comparison. Each case refers to the ordered, shared catalog of declared calls.
 */
record ComparisonReport(int schemaVersion, String model, String code, String beforeDigest, String afterDigest,
        List<Binding> calls, List<Row> cases, int passed, int failed, int changed, int incomplete, boolean showValues,
        boolean requireCallCoverage, int coverageGaps, String casesSha256, ContractReport contract, Verdict verdict) {
    record Binding(String caller, String nodeId, String before, String after, String beforeDigest, String afterDigest,
            String status) {}

    record Sample(FlowCases.Outcome outcome, JsonNode output, List<Integer> calls) {}

    record Row(int number, String name, String status, String beforeStatus, String afterStatus, List<String> fields,
            Map<String, String> before, Map<String, String> after, List<Integer> beforeCalls,
            List<Integer> afterCalls) {
        boolean passed() {
            return "PASS".equals(beforeStatus) && "PASS".equals(afterStatus);
        }
    }

    private record Site(String caller, String nodeId) {}

    record Catalog(List<Binding> calls, ComparisonTrace.Index before, ComparisonTrace.Index after) {}

    static ComparisonReport of(Catalog catalog, List<Row> rows, boolean showValues, boolean requireCallCoverage,
            String casesSha256, ContractReport contract) {
        int passed = 0;
        int changed = 0;
        int incomplete = 0;
        Set<Integer> before = new HashSet<>();
        Set<Integer> after = new HashSet<>();
        for (Row row : rows) {
            if (row.beforeCalls() != null) {
                before.addAll(row.beforeCalls());
            }
            if (row.afterCalls() != null) {
                after.addAll(row.afterCalls());
            }
            if (row.passed()) {
                passed++;
            }
            if ("CHANGED".equals(row.status())) {
                changed++;
            } else if ("INCOMPLETE".equals(row.status())) {
                incomplete++;
            }
        }
        int gaps = 0;
        for (int i = 0; i < catalog.calls().size(); i++) {
            Binding call = catalog.calls().get(i);
            if (!"UNCHANGED".equals(call.status())
                    && ((call.before() != null && !before.contains(i)) || (call.after() != null && !after.contains(i)))) {
                gaps++;
            }
        }
        Definition root = catalog.before().root();
        Verdict verdict = contract == null ? Verdict.PASS : contract.status();
        if (rows
            .stream()
            .anyMatch(row -> "OUTPUT_MISMATCH".equals(row.beforeStatus()) || "OUTPUT_MISMATCH"
                        .equals(row.afterStatus()))) {
            verdict = Verdict.FAIL;
        } else if (verdict == Verdict.PASS && (incomplete > 0 || (requireCallCoverage && gaps > 0))) {
            verdict = Verdict.INCOMPLETE;
        }
        return new ComparisonReport(1, root.modelType().name(), root.code(), root.sourceDigest(),
                catalog.after().root().sourceDigest(), catalog.calls(), List.copyOf(rows), passed, rows.size() - passed,
                changed, incomplete, showValues, requireCallCoverage, gaps, casesSha256, contract, verdict);
    }

    static Catalog catalog(ProcessPreflightGraph before, ProcessPreflightGraph after) {
        // Two classpath files can declare the same code in one graph. Never pair their sites by order.
        Set<String> ambiguous = new HashSet<>();
        for (var graph : List.of(before, after)) {
            Map<String, Definition> callers = new HashMap<>();
            for (Call call : graph.calls()) {
                Definition previous = callers.putIfAbsent(call.caller().code(), call.caller());
                if (previous != null && !previous.equals(call.caller())) {
                    ambiguous.add(previous.code());
                }
            }
        }
        var left = index(before, ambiguous);
        var right = index(after, ambiguous);
        var sites = new TreeSet<>(Comparator.comparing(Site::caller).thenComparing(Site::nodeId));
        sites.addAll(left.keySet());
        sites.addAll(right.keySet());
        List<Binding> result = new ArrayList<>();
        Map<ComparisonTrace.Edge, Integer> beforeSites = new HashMap<>();
        Map<ComparisonTrace.Edge, Integer> afterSites = new HashMap<>();
        for (Site site : sites) {
            Call original = left.get(site);
            Call candidate = right.get(site);
            ComparisonTrace.Index.add(beforeSites, original, result.size());
            ComparisonTrace.Index.add(afterSites, candidate, result.size());
            Definition a = original == null ? null : original.target();
            Definition b = candidate == null ? null : candidate.target();
            String status = a == null ? "ADDED" : b == null ? "REMOVED" : a.equals(b) ? "UNCHANGED" : "CHANGED";
            result.add(
                    new Binding(site.caller(), site.nodeId(), a == null ? null : a.code(), b == null ? null : b.code(),
                            a == null ? null : a.sourceDigest(), b == null ? null : b.sourceDigest(), status));
        }
        return new Catalog(List.copyOf(result), new ComparisonTrace.Index(before.root(), beforeSites),
                new ComparisonTrace.Index(after.root(), afterSites));
    }

    private static Map<Site, Call> index(ProcessPreflightGraph graph, Set<String> ambiguous) {
        Map<Site, Call> index = new HashMap<>();
        for (Call call : graph.calls()) {
            Definition caller = call.caller();
            String key = ambiguous.contains(caller.code()) ? caller.code() + "@" + caller.sourceDigest() : caller.code();
            if (index.put(new Site(key, call.nodeId()), call) != null) {
                throw new IllegalStateException("Ambiguous call site");
            }
        }
        return index;
    }

    static Row row(int number, String name, Sample before, Sample after, boolean showValues) {
        JsonNode left = before.output();
        JsonNode right = after.output();
        boolean complete = left != null && right != null;
        List<String> fields = List.of();
        if (complete) {
            var keys = new TreeSet<>(left.propertyNames());
            keys.addAll(right.propertyNames());
            fields = keys
                .stream()
                .filter(key -> !left.has(key) || !right.has(key) || !FlowCases.same(left.get(key), right.get(key)))
                .toList();
        }
        String status = !complete ? "INCOMPLETE" : fields.isEmpty() ? "UNCHANGED" : "CHANGED";
        return new Row(number, showValues ? name : null, status, before.outcome().name(), after.outcome().name(), fields,
                showValues ? values(left, fields) : null, showValues ? values(right, fields) : null, before.calls(),
                after.calls());
    }

    // Preserve large integers and nested values exactly through the browser's JSON parser.
    private static Map<String, String> values(JsonNode output, List<String> fields) {
        if (output == null) {
            return null;
        }
        Map<String, String> values = new TreeMap<>();
        for (String field : fields) {
            if (output.has(field)) {
                values.put(field, FlowRunner.JSON.writeValueAsString(output.get(field)));
            }
        }
        return values;
    }

    String html() throws IOException {
        try (var stream = Objects.requireNonNull(ComparisonReport.class.getResourceAsStream("comparison.html"))) {
            String template = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            String encoded = Base64.getEncoder().encodeToString(FlowRunner.JSON.writeValueAsBytes(this));
            return template.replace("__COMPARISON_BASE64__", encoded);
        }
    }

    String text() {
        StringBuilder out = new StringBuilder("Verdict: ")
            .append(verdict)
            .append("  ")
            .append(code)
            .append(" (")
            .append(model)
            .append(")  root ")
            .append(beforeDigest.equals(afterDigest) ? "UNCHANGED" : "CHANGED")
            .append('\n');
        if (contract == null) {
            out.append("Business contract: not checked\n");
        } else {
            contract.appendTo(out);
        }
        out.append("Cases sha256=").append(casesSha256).append('\n');
        for (int i = 0; i < calls.size(); i++) {
            Binding call = calls.get(i);
            out
                .append("  [")
                .append(i)
                .append("]  ")
                .append(call.status())
                .append("  ")
                .append(call.caller())
                .append(" / ")
                .append(FlowRunner.JSON.writeValueAsString(call.nodeId()))
                .append("  ")
                .append(label(call.before(), call.beforeDigest()))
                .append(" -> ")
                .append(label(call.after(), call.afterDigest()))
                .append('\n');
        }
        out
            .append("Changed call sites lacking coverage: ")
            .append(coverageGaps)
            .append(requireCallCoverage ? " (required)" : " (informational)")
            .append('\n');
        out
            .append("Cases: ")
            .append(cases.size())
            .append("  changed: ")
            .append(changed)
            .append("  incomplete: ")
            .append(incomplete)
            .append("  passed: ")
            .append(passed)
            .append("  failed: ")
            .append(failed);
        for (Row row : cases) {
            out.append("\n  #").append(row.number()).append("  ").append(row.status());
            if (showValues) {
                out.append("  ").append(FlowRunner.JSON.writeValueAsString(row.name()));
            }
            if (!row.passed()) {
                out.append("  before=").append(row.beforeStatus()).append(" after=").append(row.afterStatus());
            }
            out
                .append("\n    Visited calls: before=")
                .append(visited(row.beforeCalls()))
                .append(" after=")
                .append(visited(row.afterCalls()));
            for (String field : row.fields()) {
                out.append("\n    ").append(FlowRunner.JSON.writeValueAsString(field));
                if (showValues) {
                    out
                        .append("  ")
                        .append(row.before().getOrDefault(field, "<missing>"))
                        .append(" -> ")
                        .append(row.after().getOrDefault(field, "<missing>"));
                }
            }
        }
        return out.toString();
    }

    private static String visited(List<Integer> calls) {
        return calls == null ? "unknown" : calls.toString();
    }

    private static String label(String code, String digest) {
        return code == null ? "<none>" : code + "@" + digest.substring(0, 12);
    }
}
