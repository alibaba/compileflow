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
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightOptions;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightReport;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.workbench.server.config.WorkbenchExecutionProperties;
import com.alibaba.compileflow.workbench.server.durable.DurableRequestLimits;
import java.io.Serial;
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

    public ProcessPreflightReport preflight(String code, ProcessModelType modelType, String xmlContent) {
        ProcessDefinition definition;
        try {
            definition = ProcessDefinition.inline(modelType, code, xmlContent);
        } catch (IllegalArgumentException exception) {
            throw new InvalidProcessDefinitionException(exception.getMessage(), exception);
        }
        if (durable == null) {
            var report = engine.tooling().preflight(definition, ProcessPreflightOptions.strict());
            var response =
                    ProcessPreflightReport
                .builder()
                .code(report.getCode())
                .totalDurationMs(report.getTotalDurationMs());
            for (var item : report.getItems()) {
                String outcome = switch (item.getStatus()) {
                    case PASS -> "passed";
                    case FAIL -> "failed";
                    case TIMEOUT -> "timed out";
                };
                // Local compiler/parser diagnostics may contain source literals. HTTP exposes
                // the stage and outcome, without guessing safe fragments of exception text.
                response.addItem(item.getType(), item.getStatus(), item.getDurationMs(),
                        "Process " + item.getType() + " stage " + outcome + ".");
            }
            return response.build();
        }
        return limits.prepare(() -> {
            long started = System.nanoTime();
            ProcessPreflightReport.ItemStatus status = ProcessPreflightReport.ItemStatus.PASS;
            String message;
            try {
                var prepared = durable.prepare(definition);
                message = "Durable runtime preparation passed for " + prepared.definitionCount()
                        + " definitions; digest=" + prepared.definitionDigest()
                        + ". Admission and worker readiness are checked separately.";
            } catch (DurableProcessException failure) {
                status = ProcessPreflightReport.ItemStatus.FAIL;
                message = "Durable preparation failed: " + failure.getErrorCode();
                // Only bounded diagnostic identifiers cross the HTTP boundary; compiler
                // messages and causes may contain source literals or application details.
                for (String key : new String[] {"processCode", "nodeId", "problemCode", "causeCode"}) {
                    String value = failure.getContext().get(key);
                    if (value != null && value.matches("[a-zA-Z0-9._:-]{1,256}")) {
                        message += "; " + key + "=" + value;
                    }
                }
            }
            long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
            return ProcessPreflightReport
                .builder()
                .code(code)
                .totalDurationMs(elapsed)
                .addItem(ProcessPreflightReport.ItemType.RUNTIME_CHECK, status, elapsed, message)
                .build();
        });
    }

    static final class InvalidProcessDefinitionException extends IllegalArgumentException {
        @Serial
        private static final long serialVersionUID = 1L;

        InvalidProcessDefinitionException(String message, IllegalArgumentException cause) {
            super(message, cause);
        }
    }
}
