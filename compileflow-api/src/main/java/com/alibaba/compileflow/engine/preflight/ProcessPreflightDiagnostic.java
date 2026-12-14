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
package com.alibaba.compileflow.engine.preflight;

import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ErrorCode;
import com.alibaba.compileflow.engine.ProcessIdentifiers;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Source-free failure classification and optional authoring location.
 *
 * <p>Messages and exception causes remain separate local diagnostics. Locations contain only
 * bounded identifiers; they must never contain expressions, payloads or source literals.
 *
 * @param errorCode stable engine failure classification
 * @param nodeId optional owning node
 * @param fieldPath optional field within the owning node
 * @author yusu
 */
public record ProcessPreflightDiagnostic(ErrorCode errorCode, String nodeId, String fieldPath) {
    private static final Pattern NODE_ID = Pattern.compile("[\\p{L}\\p{M}\\p{N}\\p{So}._:$-]+");
    private static final Pattern FIELD_PATH = Pattern.compile("[a-zA-Z0-9._:-]{1,128}");

    public ProcessPreflightDiagnostic {
        Objects.requireNonNull(errorCode, "errorCode");
        nodeId = safeNodeId(nodeId);
        fieldPath = fieldPath != null && FIELD_PATH.matcher(fieldPath).matches() ? fieldPath : null;
    }

    /**
     * Projects only the classified error and authoring location, never the message or source.
     */
    public static ProcessPreflightDiagnostic from(CompileFlowException failure) {
        var context = failure.getContext();
        return new ProcessPreflightDiagnostic(failure.getErrorCode(),
                context.get("nodeId") instanceof String node ? node : null,
                context.get("fieldPath") instanceof String field ? field : null);
    }

    /**
     * Keeps bounded, displayable node identifiers for diagnostics, excluding whitespace and source punctuation.
     * This is a projection only. It never rewrites an identity or admits a Process definition.
     *
     * @param value candidate node identifier
     * @return the original identifier or null if it cannot be included
     */
    public static String safeNodeId(String value) {
        return value != null && value.codePointCount(0, value.length()) <= ProcessIdentifiers.MAX_NODE_ID_LENGTH
                && NODE_ID.matcher(value).matches()
                ? value
                : null;
    }
}
