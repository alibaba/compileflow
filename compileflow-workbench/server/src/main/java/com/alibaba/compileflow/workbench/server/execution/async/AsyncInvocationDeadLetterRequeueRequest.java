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
package com.alibaba.compileflow.workbench.server.execution.async;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.alibaba.compileflow.workbench.server.api.RequestValidationException;
import com.alibaba.compileflow.workbench.server.api.RequestValueParser;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

/**
 * A bounded, explicit set of observed dead-letter generations. Retries never select new members.
 */
public record AsyncInvocationDeadLetterRequeueRequest(
        @JsonProperty(required = true) @ArraySchema(
                minItems = 1, maxItems = 500, uniqueItems = true,
                arraySchema = @Schema(
                        description = "Each invocationId must occur exactly once, regardless of expectedRedriveCount.")) List<Invocation> invocations) {
    public static final int MAX_INVOCATIONS = 500;

    public AsyncInvocationDeadLetterRequeueRequest {
        if (invocations == null) {
            throw new RequestValidationException("invocations must contain between 1 and 500 entries");
        }
        var snapshot = new ArrayList<Invocation>();
        for (Invocation invocation : invocations) {
            if (snapshot.size() == MAX_INVOCATIONS) {
                throw new RequestValidationException("invocations must contain between 1 and 500 entries");
            }
            snapshot.add(invocation);
        }
        if (snapshot.isEmpty()) {
            throw new RequestValidationException("invocations must contain between 1 and 500 entries");
        }
        var ids = new HashSet<String>();
        for (Invocation invocation : snapshot) {
            if (invocation == null || !ids.add(invocation.invocationId())) {
                throw new RequestValidationException("invocations must be non-null with unique invocationId values");
            }
        }
        invocations = List.copyOf(snapshot);
    }

    /**
     * A specific invocation and its last observed redrive count.
     */
    @Schema(name = "AsyncInvocationRequeueTarget")
    public record Invocation(
            @JsonProperty(required = true) @Schema(
                    minLength = 1, maxLength = 128, pattern = "^[A-Za-z0-9][A-Za-z0-9._:@-]*$") String invocationId,
            @JsonProperty(required = true) @Schema(minimum = "0", maximum = "2147483646") Integer expectedRedriveCount) {
        public Invocation {
            try {
                invocationId = RequestValueParser.requiredInvocationId(invocationId);
            } catch (IllegalArgumentException invalid) {
                throw new RequestValidationException(invalid.getMessage(), invalid);
            }
            AsyncInvocationRequeueRequest.requireGeneration(expectedRedriveCount);
        }
    }
}
