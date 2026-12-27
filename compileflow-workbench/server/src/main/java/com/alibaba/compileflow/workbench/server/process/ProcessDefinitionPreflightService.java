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
package com.alibaba.compileflow.workbench.server.process;

import com.alibaba.compileflow.durable.api.DurableProcessTooling;
import com.alibaba.compileflow.durable.api.DurableProcessEngine;
import com.alibaba.compileflow.durable.api.error.DurableProcessException;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightDiagnostic;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightOptions;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.workbench.server.config.WorkbenchExecutionProperties;
import com.alibaba.compileflow.workbench.server.durable.DurableRequestLimits;
import java.io.Serial;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Validates explicit Process definitions without publishing or executing them.
 *
 * @author yusu
 */
@Service
public final class ProcessDefinitionPreflightService {
    private final ProcessEngine engine;
    private final DurableProcessTooling durable;
    private final DurableRequestLimits limits;

    public ProcessDefinitionPreflightService(ProcessEngine engine) {
        this.engine = Objects.requireNonNull(engine, "engine");
        this.durable = null;
        this.limits = null;
    }

    @Autowired
    public ProcessDefinitionPreflightService(ProcessEngine engine, ObjectProvider<DurableProcessEngine> durableEngines,
            WorkbenchExecutionProperties properties, DurableRequestLimits limits) {
        this.engine = Objects.requireNonNull(engine, "engine");
        this.durable = properties.target() == WorkbenchExecutionProperties.Target.DURABLE
                ? Objects.requireNonNull(durableEngines.getObject().tooling(), "engine.tooling()")
                : null;
        this.limits = limits;
    }

    public boolean isDurable() {
        return durable != null;
    }

    public PreflightReportResponse preflight(String code, ProcessModelType modelType, String xmlContent) {
        ProcessDefinition definition;
        try {
            definition = ProcessDefinition.inline(modelType, code, xmlContent);
        } catch (IllegalArgumentException exception) {
            throw new InvalidProcessDefinitionException(exception.getMessage(), exception);
        }
        if (durable == null) {
            return PreflightReportResponse.from(engine
                .tooling()
                .preflight(definition, ProcessPreflightOptions.strict()));
        }
        return limits.prepare(() -> prepareDurable(code, definition));
    }

    private PreflightReportResponse prepareDurable(String code, ProcessDefinition definition) {
        long started = System.nanoTime();
        try {
            var prepared = durable.prepare(definition);
            String message = "Durable runtime preparation passed for " + prepared.definitionCount()
                    + " definitions; digest=" + prepared.definitionDigest()
                    + ". Admission and worker readiness are checked separately.";
            return durableReport(code, started, PreflightItemResponse.ItemStatus.PASS, message, null);
        } catch (DurableProcessException failure) {
            return durableReport(code, started, PreflightItemResponse.ItemStatus.FAIL, durableFailureMessage(failure),
                    durableDiagnostic(code, failure));
        }
    }

    private static PreflightReportResponse durableReport(String code, long started,
            PreflightItemResponse.ItemStatus status, String message, PreflightDiagnosticResponse diagnostic) {
        long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
        var overall = status == PreflightItemResponse.ItemStatus.PASS
                ? PreflightReportResponse.OverallStatus.PASS
                : PreflightReportResponse.OverallStatus.FAIL;
        return new PreflightReportResponse(code, overall, elapsed,
                List.of(
                        new PreflightItemResponse(PreflightItemResponse.ItemType.RUNTIME_CHECK, status, elapsed, message,
                                diagnostic)));
    }

    private static String durableFailureMessage(DurableProcessException failure) {
        String message = "Durable preparation failed: " + failure.getErrorCode();
        // Only bounded diagnostic identifiers cross the HTTP boundary; never compiler text.
        for (String key : List.of("processCode", "nodeId", "problemCode", "causeCode")) {
            String value = safeContext(failure, key);
            if (value != null) {
                message += "; " + key + "=" + value;
            }
        }
        return message;
    }

    private static PreflightDiagnosticResponse durableDiagnostic(String code, DurableProcessException failure) {
        String classification = safeContext(failure, "problemCode");
        if (classification == null) {
            classification = safeContext(failure, "causeCode");
        }
        if (classification == null) {
            classification = failure.getErrorCode().name();
        }
        String owner = safeContext(failure, "processCode");
        // A child process can have the same node ID as the draft being published.
        // Never attach that child node to the current document's diagnostic location.
        String nodeId = code.equals(owner) ? safeContext(failure, "nodeId") : null;
        String field = code.equals(owner) ? safeContext(failure, "fieldPath") : null;
        return new PreflightDiagnosticResponse(classification,
                "Review the process definition and the Durable host configuration." + PreflightDiagnosticResponse.hint(
                        field), nodeId, field);
    }

    private static String safeContext(DurableProcessException failure, String key) {
        String value = failure.getContext().get(key);
        if ("nodeId".equals(key)) {
            return ProcessPreflightDiagnostic.safeNodeId(value);
        }
        if ("fieldPath".equals(key)) {
            return value != null && value.matches("[a-zA-Z0-9._:-]{1,128}") ? value : null;
        }
        return value != null && value.matches("[a-zA-Z0-9._:-]{1,256}") ? value : null;
    }

    static final class InvalidProcessDefinitionException extends IllegalArgumentException {
        @Serial
        private static final long serialVersionUID = 1L;

        InvalidProcessDefinitionException(String message, IllegalArgumentException cause) {
            super(message, cause);
        }
    }
}
