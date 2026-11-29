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
package com.alibaba.compileflow.workbench.server.execution;

import com.alibaba.compileflow.deploy.spring.boot.autoconfigure.properties.CompileFlowDeploymentProperties;
import com.alibaba.compileflow.workbench.server.config.CompileFlowWorkbenchServerProperties;
import com.alibaba.compileflow.workbench.server.config.WorkbenchExecutionProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.Operation;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Reports the configured execution target, enabled operations, and routing guarantees.
 */
@RestController
public final class ExecutionCapabilitiesController {
    private final WorkbenchExecutionProperties execution;
    private final CompileFlowWorkbenchServerProperties server;
    private final CompileFlowDeploymentProperties deployment;

    public ExecutionCapabilitiesController(WorkbenchExecutionProperties execution,
            CompileFlowWorkbenchServerProperties server, CompileFlowDeploymentProperties deployment) {
        this.execution = execution;
        this.server = server;
        this.deployment = deployment;
    }

    @GetMapping("/api/execution-capabilities")
    @Operation(operationId = "getExecutionCapabilities")
    public Capabilities capabilities() {
        boolean durable = execution.target() == WorkbenchExecutionProperties.Target.DURABLE;
        return new Capabilities(execution.target(), execution.environment(), !durable || execution.admissionEnabled(),
                        server.getPreviewExecution().isEnabled()
                && (!durable || execution.environment() == WorkbenchExecutionProperties.Environment.PREVIEW),
                durable && execution.resultsEnabled(), durable && execution.operatorEnabled(),
                deployment.getTopology() == CompileFlowDeploymentProperties.Topology.EMBEDDED
                ? RouteCompletion.LOCAL_EXECUTABLE
                : RouteCompletion.AUTHORITY_VISIBLE);
    }

    public enum RouteCompletion {
        AUTHORITY_VISIBLE,
        LOCAL_EXECUTABLE
    }

    public record Capabilities(@JsonProperty(required = true) WorkbenchExecutionProperties.Target target,
            @JsonProperty(required = true) WorkbenchExecutionProperties.Environment environment,
            @JsonProperty(required = true) boolean admissionEnabled,
            @JsonProperty(required = true) boolean previewEnabled, @JsonProperty(required = true) boolean resultsEnabled,
            @JsonProperty(required = true) boolean operatorEnabled,
            @JsonProperty(required = true) RouteCompletion routeCompletion) {}
}
