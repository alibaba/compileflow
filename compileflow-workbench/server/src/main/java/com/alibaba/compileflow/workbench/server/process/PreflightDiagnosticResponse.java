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

import com.alibaba.compileflow.engine.preflight.ProcessPreflightDiagnostic;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.Objects;

/**
 * Safe classification and location of a preflight failure, excluding raw compiler messages.
 *
 * @author yusu
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record PreflightDiagnosticResponse(@JsonProperty(required = true) String problemCode,
        @JsonProperty(required = true) String safeMessage, String nodeId, String fieldPath) {
    public PreflightDiagnosticResponse {
        Objects.requireNonNull(problemCode, "problemCode");
        Objects.requireNonNull(safeMessage, "safeMessage");
    }

    static PreflightDiagnosticResponse from(ProcessPreflightDiagnostic diagnostic) {
        if (diagnostic == null) {
            return null;
        }
        String field = diagnostic.fieldPath();
        String message = diagnostic.errorCode().getMessage() + "." + hint(field);
        return new PreflightDiagnosticResponse(diagnostic.errorCode().name(), message, diagnostic.nodeId(), field);
    }

    static String hint(String field) {
        return field == null
                ? ""
                : switch (field) {
            case "action" -> " Check the action type, configuration and input/output mappings.";
            case "scriptFormat" -> " Choose a supported script language.";
            case "script" -> " Check the script source and its input/output mappings.";
            case "id" -> " Choose a unique node ID of at most 512 Unicode code points. The root scope reserves $root.";
            case "input.source" -> " Check the input expression, visible variables and target type.";
            case "input.target" -> " Select a declared parameter of the called process.";
            case "input.value" -> " Check the literal against the called parameter type.";
            case "collection" -> " Select a visible collection variable declared as an Iterable or array.";
            case "itemType" -> " Check the item type against the collection element type.";
            case "output.source", "output.target" -> " Check the declared variables and types of the output mapping.";
            case "messageRef" -> " Reference one local message with a valid event name.";
            case "event" -> " Check the event name, including its length and surrounding whitespace.";
            case "wait.deadline" -> " Use at most one valid relative or absolute deadline.";
            case "wait.output" -> " Check the Wait output variables, their types and duplicate mappings.";
            default -> "";
        };
    }
}
