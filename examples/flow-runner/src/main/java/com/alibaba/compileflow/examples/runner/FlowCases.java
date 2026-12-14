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

import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessEngineFactory;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightReport;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;

/**
 * Runs a complete case file through both backends without including case values in reports.
 */
final class FlowCases {
    static final int MAX_BYTES = 1024 * 1024;
    private static final int MAX_CASES = 256;
    private static final TypeReference<Map<String, Object>> INPUT = new TypeReference<>() {
    };

    private FlowCases() {
    }

    static int run(ProcessDefinition.Inline definition, Path file, FlowCaseReport.Format format, PrintStream out,
            PrintStream err) {
        List<Example> examples;
        FlowCaseReport.Binding binding;
        try {
            // Parse and identify the same bytes. Actions may change the files during execution.
            String text = FlowRunner.readUtf8(file, MAX_BYTES);
            examples = parse(text, false);
            binding = format == FlowCaseReport.Format.BOUND_JUNIT ? FlowCaseReport.Binding.of(definition, text) : null;
        } catch (IOException | JacksonException | IllegalArgumentException invalid) {
            err.println("Invalid --cases file. Use a UTF-8 JSON array of 1 to 256 cases within 1 MiB.");
            err.println("Each case requires a unique name, input object and expected object. Use unique keys only.");
            return 2;
        }

        FlowCaseReport report;
        try (ProcessEngine compiled = engine(ProcessRuntimeMode.COMPILED);
                ProcessEngine interpreted = engine(ProcessRuntimeMode.INTERPRETED)) {
            boolean compiledReady = preflight(compiled, definition, ProcessRuntimeMode.COMPILED, err);
            boolean interpretedReady = preflight(interpreted, definition, ProcessRuntimeMode.INTERPRETED, err);
            if (compiledReady && interpretedReady) {
                report = execute(definition, examples, compiled, interpreted, err);
            } else {
                var blocked = new FlowCaseReport.Result(compiledReady ? Outcome.NOT_RUN : Outcome.PREFLIGHT_FAILED,
                        interpretedReady ? Outcome.NOT_RUN : Outcome.PREFLIGHT_FAILED);
                report = new FlowCaseReport(Collections.nCopies(examples.size(), blocked));
            }
        } catch (RuntimeException | LinkageError failure) {
            err.println("ENGINE FAIL");
            var failed = new FlowCaseReport.Result(Outcome.ENGINE_FAILED, Outcome.ENGINE_FAILED);
            report = new FlowCaseReport(Collections.nCopies(examples.size(), failed));
        }
        return report.write(format, binding, out);
    }

    static List<Example> parse(String text, boolean comparison) {
        JsonNode cases = FlowRunner.JSON.readTree(text);
        if (cases == null || !cases.isArray() || cases.isEmpty() || cases.size() > MAX_CASES) {
            throw new IllegalArgumentException("Invalid cases array");
        }
        Set<String> names = new HashSet<>();
        List<Example> examples = new ArrayList<>(cases.size());
        for (JsonNode example : cases) {
            JsonNode name = example.path("name");
            JsonNode input = example.path("input");
            JsonNode expected = example.path("expected");
            boolean override = comparison && example.has("expectedAfter");
            JsonNode expectedAfter = override ? example.path("expectedAfter") : expected;
            if (!example.isObject() || example.size() != (override ? 4 : 3) || !name.isString()
                    || name.asString().isBlank() || !names.add(name.asString().strip()) || !input.isObject()
                    || !expected.isObject() || !expectedAfter.isObject()) {
                throw new IllegalArgumentException("Invalid case");
            }
            // Validate the entire suite up front. Each execution gets its own nested input objects.
            examples.add(new Example(name.asString().strip(), inputBytes(input), expected, expectedAfter));
        }
        return examples;
    }

    static byte[] inputBytes(JsonNode input) {
        byte[] encoded = FlowRunner.JSON.writeValueAsBytes(input);
        FlowRunner.JSON.readValue(encoded, INPUT);
        return encoded;
    }

    private static ProcessEngine engine(ProcessRuntimeMode mode) {
        return ProcessEngineFactory.create(ProcessEngineConfig.builder().runtimeMode(mode).build());
    }

    private static boolean preflight(ProcessEngine engine, ProcessDefinition definition, ProcessRuntimeMode mode,
            PrintStream err) {
        try {
            ProcessPreflightReport report = engine.tooling().preflight(definition, FlowRunner.CHECK);
            for (var item : report.getItems()) {
                err.println(mode + " " + item.getType() + " " + item.getStatus());
            }
            return report.getOverallStatus() == ProcessPreflightReport.OverallStatus.PASS;
        } catch (RuntimeException | LinkageError failure) {
            err.println(mode + " PREFLIGHT FAIL");
            return false;
        }
    }

    private static FlowCaseReport execute(ProcessDefinition definition, List<Example> examples, ProcessEngine compiled,
            ProcessEngine interpreted, PrintStream err) {
        List<FlowCaseReport.Result> results = new ArrayList<>(examples.size());
        for (int i = 0; i < examples.size(); i++) {
            Example example = examples.get(i);
            Outcome first = observe(compiled, definition, example.input()).against(example.expected());
            Outcome second = observe(interpreted, definition, example.input()).against(example.expected());
            var result = new FlowCaseReport.Result(first, second);
            results.add(result);
            if (!result.passed()) {
                err.println("case " + (i + 1) + " " + result.description());
            }
        }
        return new FlowCaseReport(results);
    }

    static Observation observe(ProcessEngine engine, ProcessDefinition definition, byte[] input) {
        try {
            var result = engine.execute(definition, FlowRunner.JSON.readValue(input, INPUT));
            if (result.isFailure()) {
                return new Observation(Outcome.EXECUTION_FAILED, null);
            }
            if (result.getExecution().getReachedTrigger().isPresent()) {
                return new Observation(Outcome.TRIGGER, null);
            }
            JsonNode actual = FlowRunner.JSON.readTree(FlowRunner.JSON.writeValueAsBytes(result.getOutput()));
            return new Observation(Outcome.PASS, actual, result.getExecution().getInvocationId());
        } catch (JacksonException failure) {
            return new Observation(Outcome.INVALID_OUTPUT, null);
        } catch (RuntimeException | LinkageError failure) {
            return new Observation(Outcome.EXECUTION_FAILED, null);
        }
    }

    static boolean same(JsonNode left, JsonNode right) {
        return left.equals(FlowCases::compareValues, right);
    }

    // JSON has a single number type. Avoid rounding expected decimals through a double.
    private static int compareValues(JsonNode left, JsonNode right) {
        if (left.isNumber() && right.isNumber()) {
            return left.decimalValue().compareTo(right.decimalValue());
        }
        return left.toString().compareTo(right.toString());
    }

    record Example(String name, byte[] input, JsonNode expected, JsonNode expectedAfter) {}

    record Observation(Outcome outcome, JsonNode output, String invocationId) {
        Observation(Outcome outcome, JsonNode output) {
            this(outcome, output, null);
        }

        Outcome against(JsonNode expected) {
            return outcome == Outcome.PASS && !same(expected, output) ? Outcome.OUTPUT_MISMATCH : outcome;
        }
    }

    enum Outcome {
        PASS,
        NOT_RUN,
        PREFLIGHT_FAILED,
        ENGINE_FAILED,
        EXECUTION_FAILED,
        TRIGGER,
        INVALID_OUTPUT,
        OUTPUT_MISMATCH,
        MODES_DISAGREE
    }
}
