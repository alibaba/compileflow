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

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Explicit host binding; never inferred from XML, version metadata, or Alias names.
 *
 * @param target explicit host execution target
 * @param environment production or physically isolated preview role
 * @param admissionEnabled whether new Durable Runs may be accepted
 * @param resultsEnabled whether explicit result payload reads are enabled
 * @param operatorEnabled whether native control and reconciliation commands are enabled
 * @param admissionConcurrency concurrent admission limit without queuing
 * @param preflightConcurrency concurrent preparation limit without queuing
 * @param queryConcurrency concurrent read limit without queuing
 * @param operatorConcurrency concurrent operator command limit without queuing
 */
@ConfigurationProperties(prefix = "compileflow.workbench.execution", ignoreUnknownFields = false)
@Validated
public record WorkbenchExecutionProperties(@DefaultValue("PROCESS") @NotNull Target target,
        @DefaultValue("PRODUCTION") @NotNull Environment environment, @DefaultValue("true") boolean admissionEnabled,
        @DefaultValue("false") boolean resultsEnabled, @DefaultValue("false") boolean operatorEnabled,
        @DefaultValue("4") @Min(1) @Max(256) int admissionConcurrency,
        @DefaultValue("2") @Min(1) @Max(256) int preflightConcurrency,
        @DefaultValue("16") @Min(1) @Max(256) int queryConcurrency,
        @DefaultValue("4") @Min(1) @Max(256) int operatorConcurrency) {
    public enum Target {
        PROCESS,
        DURABLE
    }

    public enum Environment {
        PRODUCTION,
        PREVIEW
    }

    public static WorkbenchExecutionProperties defaults() {
        return new WorkbenchExecutionProperties(Target.PROCESS, Environment.PRODUCTION, true, false, false, 4, 2, 16, 4);
    }
}
