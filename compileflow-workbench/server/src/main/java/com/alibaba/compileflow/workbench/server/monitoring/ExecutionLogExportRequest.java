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
package com.alibaba.compileflow.workbench.server.monitoring;

import com.alibaba.compileflow.workbench.server.api.RequestValidationException;
import com.alibaba.compileflow.workbench.server.api.RequestValueParser;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Execution log export filter.
 *
 * @param processCode           optional process code
 * @param status             optional execution status
 * @param keyword            optional search term
 * @param startTime          optional inclusive ISO-8601 start
 * @param endTime            optional inclusive ISO-8601 end
 * @param invocationId       optional invocation id
 * @param traceId            optional trace id
 * @param namespace          optional runtime namespace
 * @param requestedVersion   optional requested version
 * @param effectiveVersion   optional effective version
 * @param routingSource      optional routing source
 * @param routeAlias         optional route alias
 * @param routeRevision      optional positive route revision
 * @author yusu
 */
public record ExecutionLogExportRequest(String processCode, String status, String keyword, String startTime,
        String endTime, String invocationId, String traceId, String namespace, String requestedVersion,
        String effectiveVersion, String routingSource, String routeAlias,
        @Schema(pattern = RequestValueParser.POSITIVE_DECIMAL_LONG_PATTERN, maxLength = 19) String routeRevision) {
    public ExecutionLogExportRequest {
        try {
            processCode = RequestValueParser.optionalTrimmedText(processCode, "processCode");
            status = RequestValueParser.optionalTrimmedText(status, "status");
            keyword = RequestValueParser.optionalTrimmedText(keyword, "keyword");
            startTime = RequestValueParser.optionalTrimmedText(startTime, "startTime");
            endTime = RequestValueParser.optionalTrimmedText(endTime, "endTime");
            invocationId = RequestValueParser.optionalTrimmedText(invocationId, "invocationId");
            traceId = RequestValueParser.optionalTrimmedText(traceId, "traceId");
            namespace = RequestValueParser.optionalTrimmedText(namespace, "namespace");
            requestedVersion = RequestValueParser.optionalTrimmedText(requestedVersion, "requestedVersion");
            effectiveVersion = RequestValueParser.optionalTrimmedText(effectiveVersion, "effectiveVersion");
            routingSource = RequestValueParser.optionalTrimmedText(routingSource, "routingSource");
            routeAlias = RequestValueParser.optionalTrimmedText(routeAlias, "routeAlias");
        } catch (IllegalArgumentException failure) {
            throw new RequestValidationException(failure.getMessage(), failure);
        }
    }

    /**
     * Creates an empty export filter.
     *
     * @return empty filter
     */
    public static ExecutionLogExportRequest empty() {
        return new ExecutionLogExportRequest(null, null, null, null, null, null, null, null, null, null, null, null,
                null);
    }
}
