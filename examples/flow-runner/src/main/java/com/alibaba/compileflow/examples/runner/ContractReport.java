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

import com.alibaba.compileflow.examples.runner.AcceptanceContract.Input;
import com.alibaba.compileflow.examples.runner.AcceptanceContract.Kind;
import com.alibaba.compileflow.examples.runner.AcceptanceContract.Rule;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import tools.jackson.databind.JsonNode;

/**
 * Evaluate the actual outputs, independently of the regression suite and its expected values.
 */
record ContractReport(String sha256, Verdict status, List<Probe> probes) {
    enum Verdict {
        PASS,
        FAIL,
        INCOMPLETE
    }

    enum Reason {
        NO_OUTPUT,
        MISSING_FIELD,
        NOT_NUMERIC
    }

    record Probe(String id, String vary, int samples, List<Check> rules) {}

    record Check(Kind kind, String field, String limit, int violations, int incomplete, Violation firstViolation,
            Missing firstIncomplete) {}

    record Violation(int sample, String at, String previousAt, String before, String after, String previous,
            List<Integer> conflictingCases) {}

    record Missing(int sample, Reason reason) {}

    // A null side means no complete, mode-independent result. It is distinct from an explicit JSON null.
    record Outputs(JsonNode before, JsonNode after) {
        private Reason missing(Rule rule) {
            if (before == null || after == null) {
                return Reason.NO_OUTPUT;
            }
            JsonNode left = before.get(rule.field());
            JsonNode right = after.get(rule.field());
            if (left == null || right == null) {
                return Reason.MISSING_FIELD;
            }
            if (rule.kind() != Kind.UNCHANGED && (!numeric(left) || !numeric(right))) {
                return Reason.NOT_NUMERIC;
            }
            return null;
        }

        private static boolean numeric(JsonNode value) {
            return value.isNumber() && AcceptanceContract.supported(value.decimalValue());
        }
    }

    static ContractReport evaluate(AcceptanceContract contract, Function<byte[], Outputs> execute, boolean showValues,
            List<FlowCases.Example> cases) {
        var expectations = new Expectations(cases);
        List<Probe> results = new ArrayList<>();
        Verdict verdict = Verdict.PASS;
        for (var probe : contract.probes()) {
            var checks = probe.rules().stream().map(Counter::new).toList();
            Outputs previous = null;
            for (int i = 0; i < probe.inputs().size(); i++) {
                Outputs current = execute.apply(probe.inputs().get(i).bytes());
                for (Counter check : checks) {
                    check.accept(i, probe.inputs(), previous, current, showValues, expectations);
                }
                previous = current;
            }
            List<Check> rules = new ArrayList<>();
            for (Counter check : checks) {
                rules.add(check.result(showValues));
                if (check.violations > 0) {
                    verdict = Verdict.FAIL;
                } else if (check.incomplete > 0 && verdict == Verdict.PASS) {
                    verdict = Verdict.INCOMPLETE;
                }
            }
            results.add(new Probe(probe.id(), probe.vary(), probe.inputs().size(), List.copyOf(rules)));
        }
        return new ContractReport(contract.sha256(), verdict, List.copyOf(results));
    }

    // Only explain an already observed violation. Expected outputs can never supply a missing observation,
    // change a verdict or suppress a check. Match the full input and every operand of the failed relation.
    private static final class Expectations {
        private record Entry(int number, FlowCases.Example example) {}

        private final Map<JsonNode, List<Entry>> byInput = new HashMap<>();

        Expectations(List<FlowCases.Example> cases) {
            for (int i = 0; i < cases.size(); i++) {
                var example = cases.get(i);
                var input = FlowRunner.JSON.readTree(example.input());
                byInput
                    .computeIfAbsent(input, key -> new ArrayList<>())
                    .add(new Entry(i + 1, example));
            }
        }

        List<Integer> conflicts(List<Input> inputs, int index, String field, JsonNode before, JsonNode after,
                JsonNode prior) {
            int current = match(inputs.get(index), field, prior == null ? before : null, after);
            if (current == 0) {
                return List.of();
            }
            if (prior == null) {
                return List.of(current);
            }
            int previous = match(inputs.get(index - 1), field, null, prior);
            return previous == 0 ? List.of() : List.of(previous, current);
        }

        private int match(Input input, String field, JsonNode before, JsonNode after) {
            for (var entry : byInput.getOrDefault(FlowRunner.JSON.readTree(input.bytes()), List.of())) {
                var example = entry.example();
                if (example.expectedAfter().has(field) && FlowCases.same(after, example.expectedAfter().get(field))
                        && (before == null
                        || (example.expected().has(field) && FlowCases.same(before, example.expected().get(field))))) {
                    return entry.number();
                }
            }
            return 0;
        }
    }

    private static final class Counter {
        private final Rule rule;
        private int violations;
        private int incomplete;
        private Violation firstViolation;
        private Missing firstIncomplete;

        Counter(Rule rule) {
            this.rule = rule;
        }

        void accept(int index, List<Input> inputs, Outputs previous, Outputs current, boolean showValues,
                Expectations expectations) {
            boolean adjacent = rule.kind() == Kind.NON_DECREASING;
            if (adjacent && index == 0) {
                return;
            }
            Reason reason = current.missing(rule);
            if (reason == null && adjacent) {
                reason = previous.missing(rule);
            }
            if (reason != null) {
                incomplete++;
                if (firstIncomplete == null) {
                    firstIncomplete = new Missing(index + 1, reason);
                }
                return;
            }

            String field = rule.field();
            JsonNode before = current.before().get(field);
            JsonNode after = current.after().get(field);
            boolean violated = switch (rule.kind()) {
                case UNCHANGED -> !FlowCases.same(before, after);
                case NON_DECREASING -> previous.after().get(field).decimalValue().compareTo(after.decimalValue()) > 0;
                case MAX_INCREASE -> after.decimalValue().subtract(before.decimalValue()).compareTo(rule.limit()) > 0;
                case MAX_DECREASE -> before.decimalValue().subtract(after.decimalValue()).compareTo(rule.limit()) > 0;
            };
            if (violated) {
                violations++;
                if (firstViolation == null) {
                    JsonNode prior = adjacent ? previous.after().get(field) : null;
                    firstViolation = new Violation(index + 1, showValues ? inputs.get(index).at() : null,
                            showValues && adjacent ? inputs.get(index - 1).at() : null,
                            showValues ? encode(before) : null, showValues ? encode(after) : null,
                            showValues && adjacent ? encode(prior) : null,
                            expectations.conflicts(inputs, index, field, before, after, prior));
                }
            }
        }

        private static String encode(JsonNode value) {
            return FlowRunner.JSON.writeValueAsString(value);
        }

        Check result(boolean showValues) {
            String limit = showValues && rule.limit() != null ? rule.limit().toPlainString() : null;
            return new Check(rule.kind(), rule.field(), limit, violations, incomplete, firstViolation, firstIncomplete);
        }
    }

    void appendTo(StringBuilder out) {
        out.append("Business contract: ").append(status).append("  sha256=").append(sha256).append('\n');
        for (var probe : probes) {
            out.append("  ").append(probe.id()).append("  samples=").append(probe.samples());
            if (probe.vary() != null) {
                out.append("  vary=").append(FlowRunner.JSON.writeValueAsString(probe.vary()));
            }
            out.append('\n');
            for (var check : probe.rules()) {
                out.append("    ").append(check.kind()).append(' ').append(FlowRunner.JSON.writeValueAsString(check.field()));
                if (check.limit() != null) {
                    out.append("  limit=").append(check.limit());
                }
                out.append("  violations=").append(check.violations()).append("  incomplete=").append(check.incomplete());
                var first = check.firstViolation();
                if (first != null) {
                    out.append("\n      First violation at sample #").append(first.sample());
                    if (first.after() != null) {
                        if (first.previousAt() != null) {
                            out
                                .append("  input ")
                                .append(first.previousAt())
                                .append(" -> ")
                                .append(first.at())
                                .append("  candidate ")
                                .append(first.previous())
                                .append(" -> ")
                                .append(first.after());
                        } else {
                            if (first.at() != null) {
                                out.append("  input ").append(first.at());
                            }
                            out.append("  baseline ").append(first.before()).append(" -> candidate ").append(first.after());
                        }
                    }
                }
                if (first != null && !first.conflictingCases().isEmpty()) {
                    out
                        .append("\n      Expected outputs in cases ")
                        .append(first.conflictingCases())
                        .append(" conflict with this rule. Check the business requirements.");
                }
                if (check.firstIncomplete() != null) {
                    out
                        .append("\n      Incomplete at sample #")
                        .append(check.firstIncomplete().sample())
                        .append("  ")
                        .append(check.firstIncomplete().reason());
                }
                out.append('\n');
            }
        }
    }
}
