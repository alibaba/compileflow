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

import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessEngineFactory;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.config.ProcessDefinitionConfig;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightOptions;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightReport;
import com.alibaba.compileflow.examples.runner.FlowCaseReport.Format;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Checks a trusted XML file with the same engine that runs it. Execution requires an explicit
 * command. Keep diagnostics off stdout so callers can consume the selected report format.
 *
 * @author yusu
 */
public final class FlowRunner {
    static final JsonMapper JSON = JsonMapper
        .builder()
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
        .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
        .build();
    static final ProcessPreflightOptions CHECK = ProcessPreflightOptions.builder().includeProcessCalls(true).build();

    private FlowRunner() {
    }

    public static void main(String[] args) {
        PrintStream output = System.out;
        PrintStream diagnostic = System.err;
        int status;
        // Only the standalone CLI may redirect global streams. Keep action logs out of reports.
        if (args.length > 0 && "test".equals(args[0])) {
            // Case values can also appear in arbitrary action logs. Only emit our own diagnostics.
            try (PrintStream discard = new PrintStream(OutputStream.nullOutputStream())) {
                System.setOut(discard);
                System.setErr(discard);
                status = run(args, output, diagnostic);
            }
        } else {
            System.setOut(diagnostic);
            status = run(args, output, diagnostic);
        }
        System.exit(status);
    }

    static int run(String[] args, PrintStream out, PrintStream err) {
        if (args.length > 0 && "compare".equals(args[0])) {
            return FlowComparison.run(args, out, err);
        }
        boolean execute = args.length > 0 && "run".equals(args[0]);
        boolean check = args.length > 0 && "check".equals(args[0]);
        boolean test = args.length > 0 && "test".equals(args[0]);
        boolean withInput = execute && args.length == 6 && "--input".equals(args[4]);
        Format format = test ? Format.parse(args) : null;
        if (format == null && !withInput && !((check || execute) && args.length == 4)) {
            err.println("Usage: ./cf check|run TBBPM|BPMN CODE FILE [--input JSON_OBJECT (run only)]");
            err.println("       ./cf test TBBPM|BPMN CODE FILE --cases FILE.json [--junit [--bind-inputs]]");
            return 2;
        }

        ProcessDefinition.Inline definition;
        Map<String, Object> input;
        try {
            definition = ProcessDefinition.inline(ProcessModelType.valueOf(args[1]), args[2],
                    readUtf8(Path.of(args[3]), ProcessDefinitionConfig.defaults().getMaxBytes()));
            if (format != null) {
                return FlowCases.run(definition, Path.of(args[5]), format, out, err);
            }
            input = withInput ? JSON.readValue(args[5], new TypeReference<Map<String, Object>>() {
            }) : Map.of();
            if (input == null) {
                err.println("--input must be a JSON object");
                return 2;
            }
        } catch (JacksonException failure) {
            err.println("--input must be a single JSON object with unique keys");
            return 2;
        } catch (IOException | IllegalArgumentException failure) {
            err.println(test ? "Invalid definition or file" : "Invalid definition or file: " + failure.getMessage());
            return 2;
        }

        try (ProcessEngine engine = ProcessEngineFactory.create()) {
            ProcessPreflightReport report = engine.tooling().preflight(definition, CHECK);
            for (var item : report.getItems()) {
                err.println(describe(item));
            }
            if (report.getOverallStatus() != ProcessPreflightReport.OverallStatus.PASS) {
                return 1;
            }
            if (!execute) {
                return 0;
            }
            var result = engine.execute(definition, input);
            if (result.isFailure()) {
                err.println("EXECUTION FAIL " + result.getError().getCode() + " " + result.getError().getMessage());
                return 1;
            }
            if (result.getExecution().getReachedTrigger().isPresent()) {
                err.println("EXECUTION stopped at a trigger. No continuation was persisted.");
                return 3;
            }
            out.println(JSON.writeValueAsString(new TreeMap<>(result.getOutput())));
            return out.checkError() ? 1 : 0;
        } catch (CompileFlowException failure) {
            err.println(failure.getErrorCode().getCode() + " " + failure.getErrorCode().getMessage());
            return 1;
        } catch (JacksonException failure) {
            err.println("Execution completed but the output could not be serialized. Check effects before retrying.");
            return 1;
        }
    }

    static String readUtf8(Path file, int limit) throws IOException {
        try (var stream = Files.newInputStream(file)) {
            byte[] bytes = stream.readNBytes(limit + 1);
            if (bytes.length > limit) {
                throw new IOException("File exceeds " + limit + " bytes");
            }
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        }
    }

    private static String describe(ProcessPreflightReport.Item item) {
        String status = item.getType() + " " + item.getStatus();
        if (item.getStatus() == ProcessPreflightReport.ItemStatus.PASS) {
            return status;
        }
        var diagnostic = item.getDiagnostic();
        if (diagnostic != null) {
            status += " " + diagnostic.errorCode().getCode();
            if (diagnostic.nodeId() != null) {
                status += " node=" + diagnostic.nodeId();
            }
        }
        return status + " " + item.getMessage();
    }
}
