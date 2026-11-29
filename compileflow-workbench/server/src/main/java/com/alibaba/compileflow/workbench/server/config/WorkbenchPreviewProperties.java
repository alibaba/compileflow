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
package com.alibaba.compileflow.workbench.server.config;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Bounds the lifetime and each sweep of Runs in a physically isolated preview environment.
 *
 * @param maxRunAge Run age before requesting cooperative cancellation
 * @param sweepInterval delay between bounded expiry sweeps
 * @param pageSize maximum number of Runs inspected in each sweep
 */
@ConfigurationProperties(prefix = "compileflow.workbench.preview", ignoreUnknownFields = false)
@Validated
public record WorkbenchPreviewProperties(@DefaultValue("1h") Duration maxRunAge,
        @DefaultValue("30s") Duration sweepInterval, @DefaultValue("100") @Min(1) @Max(200) int pageSize) {
    @AssertTrue(message = "preview durations must be between 1 second and 30 days")
    public boolean isDurationValid() {
        return valid(maxRunAge) && valid(sweepInterval);
    }

    private static boolean valid(Duration value) {
        return value != null && value.compareTo(Duration.ofSeconds(1)) >= 0 && value.compareTo(Duration.ofDays(30)) <= 0;
    }
}
