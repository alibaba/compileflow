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
package com.alibaba.compileflow.workbench.server.deployment;

import com.alibaba.compileflow.workbench.server.api.RequestValidationException;
import com.alibaba.compileflow.workbench.server.api.RequestValueParser;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;

/**
 * Canary abort compare-and-set request.
 *
 * @param expectedRevision expected rollout revision
 * @param reason           optional operator reason
 * @author yusu
 */
public record AbortCanaryRequest(
        @NotNull @Schema(pattern = RequestValueParser.POSITIVE_DECIMAL_LONG_PATTERN, maxLength = 19) String expectedRevision,
        String reason) {
    public AbortCanaryRequest {
        try {
            reason = RequestValueParser.optionalTrimmedText(reason, "reason");
        } catch (IllegalArgumentException failure) {
            throw new RequestValidationException(failure.getMessage(), failure);
        }
    }

    /**
     * Returns a validated positive rollout revision.
     *
     * @return expected rollout revision
     */
    public long requireExpectedRevision() {
        return DeploymentRequestValidation.requirePositiveRevision(expectedRevision);
    }
}
