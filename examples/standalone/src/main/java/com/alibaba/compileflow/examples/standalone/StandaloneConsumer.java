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
package com.alibaba.compileflow.examples.standalone;

import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessEngineFactory;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.config.ProcessObservabilityConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightOptions;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightReport;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import javax.tools.ToolProvider;

/**
 * Runs both public frontends and runtime modes from an independent application JAR.
 */
public final class StandaloneConsumer {
    private static final Map<String, Object> INPUT = Map.of("units", 3, "unitPriceCents", 500, "discountPercent", 10);
    private static final List<ProcessDefinition> FLOWS = List.of(ProcessDefinition.classpath(ProcessModelType.TBBPM,
                    "standalone.quote.tbbpm", "flows/quote.bpm"),
            ProcessDefinition.classpath(ProcessModelType.BPMN, "standalone.quote.bpmn", "flows/quote.bpmn"));
    private static final ProcessDefinition INVALID =
            ProcessDefinition.classpath(ProcessModelType.TBBPM, "standalone.quote.invalid", "flows/invalid.bpm");

    private static final List<QuoteCase> VALID_QUOTES = List.of(
            new QuoteCase(INPUT, 1350),
            new QuoteCase(quoteInput(1, 30_000_000, 0), 30_000_000),
            new QuoteCase(quoteInput(2, 1_500_000_000, 50), 1_500_000_000),
            new QuoteCase(quoteInput(1, Integer.MAX_VALUE, 0), Integer.MAX_VALUE),
            new QuoteCase(quoteInput(3, 101, 15), 257),
            new QuoteCase(quoteInput(Integer.MAX_VALUE, Integer.MAX_VALUE, 100), 0));
    private static final List<Map<String, Object>> OVERFLOW_INPUTS = List.of(
            quoteInput(2, Integer.MAX_VALUE, 0),
            quoteInput(Integer.MAX_VALUE, Integer.MAX_VALUE, 1));
    private static final int QUOTES_PER_FLOW = VALID_QUOTES.size() + OVERFLOW_INPUTS.size();

    private StandaloneConsumer() {
    }

    public static void main(String[] args) throws Exception {
        require(args.length == 0, "No arguments are expected");
        require(ToolProvider.getSystemJavaCompiler() != null, "Use a full JDK with jdk.compiler");
        Path applicationJar = jarOf(StandaloneConsumer.class);
        require(applicationJar.equals(jarOf(PricingService.class)),
                "Pricing component must come from the application JAR");
        require(applicationJar.equals(jarOf(QuoteListener.class)),
                "Declared extension must come from the application JAR");
        require(!applicationJar.equals(jarOf(ProcessEngine.class)), "API must come from its independent SDK JAR");
        System.out.println("CF_STANDALONE_APPLICATION=" + applicationJar.toUri());
        System.out.println("CF_STANDALONE_API=" + jarOf(ProcessEngine.class).toUri());
        int initialCalls = PricingService.calls();
        for (ProcessRuntimeMode mode : ProcessRuntimeMode.values()) {
            run(mode, applicationJar);
        }
        require(PricingService.calls() - initialCalls == 4 * QUOTES_PER_FLOW, "Unexpected application action count");
        System.out.println("CF_STANDALONE_SUCCESS cases=4 invalidPreflights=2 closedRejections=2 actions="
                + 4 * QUOTES_PER_FLOW);
    }

    private static void run(ProcessRuntimeMode mode, Path applicationJar) throws Exception {
        int callsBefore = PricingService.calls();
        int eventsBefore = QuoteListener.observed();
        ProcessEngine engine = ProcessEngineFactory.create(ProcessEngineConfig
            .builder()
            .runtimeMode(mode)
            .observability(ProcessObservabilityConfig.builder().eventsAsync(false).build())
            .classLoader(StandaloneConsumer.class.getClassLoader())
            .build());
        try (engine) {
            require(!applicationJar.equals(jarOf(engine.getClass())), "Engine must come from its independent SDK JAR");
            System.out.println("CF_STANDALONE_ENGINE=" + jarOf(engine.getClass()).toUri());
            ProcessPreflightReport invalid = engine.tooling().preflight(INVALID, ProcessPreflightOptions.strict());
            require(invalid.getOverallStatus() == ProcessPreflightReport.OverallStatus.FAIL,
                    "A dangling transition must fail preflight");
            require(invalid
                        .getItems()
                        .stream()
                        .anyMatch(item -> item.getStatus() == ProcessPreflightReport.ItemStatus.FAIL),
                    "Invalid preflight must contain a failed stage");
            require(PricingService.calls() - callsBefore == 0, "Invalid preflight executed an application action");
            for (ProcessDefinition flow : FLOWS) {
                ProcessPreflightReport report = engine.tooling().preflight(flow, ProcessPreflightOptions.strict());
                require(report.getOverallStatus() == ProcessPreflightReport.OverallStatus.PASS,
                        "Preflight failed for " + mode + "/" + flow.modelType() + ": "
                                + report.getItems().stream()
                                        .map(item -> item.getType() + "=" + item.getStatus() + ": " + item.getMessage())
                                        .toList());
            }
            engine.runtime().warmUp(FLOWS.toArray(ProcessDefinition[]::new));
            require(PricingService.calls() - callsBefore == 0, "Preflight or warmup executed an application action");
            int expectedCalls = 0;
            for (ProcessDefinition flow : FLOWS) {
                for (QuoteCase quote : VALID_QUOTES) {
                    var result = engine.execute(flow, quote.input());
                    require(result.isSuccess(), "Execution failed for " + quote.input() + ": " + result.getError());
                    require(Map.of("totalCents", quote.totalCents()).equals(result.getOutput()),
                            "Unexpected quote: " + result.getOutput());
                    requireObservedCounts(callsBefore, eventsBefore, ++expectedCalls);
                }
                for (Map<String, Object> input : OVERFLOW_INPUTS) {
                    var result = engine.execute(flow, input);
                    require(!result.isSuccess(), "Out-of-range quote must fail: " + input);
                    requireObservedCounts(callsBefore, eventsBefore, ++expectedCalls);
                }
                System.out.println("CF_STANDALONE_CASE " + mode + " " + flow.modelType()
                        + " totalCents=1350 actions=" + QUOTES_PER_FLOW);
            }
        }
        try {
            engine.execute(FLOWS.get(0), INPUT);
            throw new AssertionError("Closed engine admitted execution");
        } catch (IllegalStateException expected) {
            require("ProcessEngine is closed".equals(expected.getMessage()), "Unexpected closed-engine failure");
        }
        require(PricingService.calls() - callsBefore == 2 * QUOTES_PER_FLOW, "Closed engine executed an application action");
        System.out.println("CF_STANDALONE_BOUNDARY " + mode + " invalidActions=0 preparationActions=0 closedActions=0");
    }

    private static Map<String, Object> quoteInput(int units, int unitPriceCents, int discountPercent) {
        return Map.of("units", units, "unitPriceCents", unitPriceCents, "discountPercent", discountPercent);
    }

    private static void requireObservedCounts(int callsBefore, int eventsBefore, int expectedCalls) {
        require(PricingService.calls() - callsBefore == expectedCalls,
                "Application action count differs from executed flows");
        require(QuoteListener.observed() - eventsBefore == expectedCalls,
                "Declared listener did not observe each execution exactly once");
    }

    private record QuoteCase(Map<String, Object> input, int totalCents) {}

    private static Path jarOf(Class<?> type) throws Exception {
        Path path = Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toRealPath();
        require(Files.isRegularFile(path) && path.getFileName().toString().endsWith(".jar"),
                "Expected packaged JAR for " + type.getName());
        return path;
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
