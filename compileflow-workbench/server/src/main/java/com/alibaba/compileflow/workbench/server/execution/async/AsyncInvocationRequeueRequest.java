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
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * One redrive bound to the invocation generation the operator observed.
 */
public record AsyncInvocationRequeueRequest(
        @JsonProperty(required = true) @Schema(minimum = "0", maximum = "2147483646") Integer expectedRedriveCount) {
    public AsyncInvocationRequeueRequest {
        requireGeneration(expectedRedriveCount);
    }

    static void requireGeneration(Integer value) {
        if (value == null || value < 0 || value == Integer.MAX_VALUE) {
            throw new RequestValidationException("expectedRedriveCount must be between 0 and 2147483646");
        }
    }
}
