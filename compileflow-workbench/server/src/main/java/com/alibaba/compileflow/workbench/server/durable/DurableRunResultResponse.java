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
package com.alibaba.compileflow.workbench.server.durable;

import com.alibaba.compileflow.durable.api.run.ProcessRunResult;
import com.alibaba.compileflow.workbench.server.api.ApiProblemException;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.Map;

/**
 * Explicit result discriminator, including active and every terminal outcome.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record DurableRunResultResponse(@JsonProperty(required = true) String runId,
        @JsonProperty(required = true) Outcome outcome, Map<String, Object> output, String errorCode,
        String errorMessage) {
    public enum Outcome {
        NOT_COMPLETED,
        SUCCEEDED,
        FAILED,
        CANCELLED
    }

    public static DurableRunResultResponse from(ProcessRunResult result) {
        if (result instanceof ProcessRunResult.Succeeded success) {
            return new DurableRunResultResponse(success.runId().value(), Outcome.SUCCEEDED, success.output(), null, null);
        }
        if (result instanceof ProcessRunResult.Failed failure) {
            return new DurableRunResultResponse(failure.runId().value(), Outcome.FAILED, null, failure.errorCode(),
                    failure.errorMessage());
        }
        if (result instanceof ProcessRunResult.Cancelled cancelled) {
            return new DurableRunResultResponse(cancelled.runId().value(), Outcome.CANCELLED, null, null, null);
        }
        if (result instanceof ProcessRunResult.NotCompleted active) {
            return new DurableRunResultResponse(active.runId().value(), Outcome.NOT_COMPLETED, null, null, null);
        }
        throw ApiProblemException.notFound("Run was not found or has been retained away");
    }
}
