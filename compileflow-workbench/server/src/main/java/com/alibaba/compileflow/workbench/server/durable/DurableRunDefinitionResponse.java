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

import com.alibaba.compileflow.durable.api.run.ProcessRunDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.workbench.server.api.RequestValueParser;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * The process definition and any Alias selection saved when the Run started.
 */
public record DurableRunDefinitionResponse(@JsonProperty(required = true) String runId,
        @JsonProperty(required = true) String namespace, @JsonProperty(required = true) String processCode,
        @JsonProperty(required = true) @Schema(nullable = true) String version,
        @JsonProperty(required = true) ProcessModelType modelType,
        @JsonProperty(required = true) String definitionDigest, @JsonProperty(required = true) String xml,
        @JsonInclude(JsonInclude.Include.NON_NULL) AdmissionOrigin aliasOrigin) {
    public static DurableRunDefinitionResponse from(ProcessRunDefinition definition) {
        var origin = definition.aliasOrigin();
        return new DurableRunDefinitionResponse(definition.runId().value(), definition.namespace(),
                definition.processCode(),
                definition.processVersion() == null ? null : definition.processVersion().version(),
                definition.modelType(), definition.definitionDigest(), definition.content(),
                origin == null
                ? null
                : new AdmissionOrigin(origin.alias(), Long.toString(origin.revision()), origin.target().name(),
                        origin.selectionReason(), origin.targetingPolicy()));
    }

    /**
     * Immutable routing attribution recorded at Run admission.
     */
    public record AdmissionOrigin(@JsonProperty(required = true) String alias,
            @JsonProperty(required = true) @Schema(
                    type = "string", pattern = RequestValueParser.POSITIVE_DECIMAL_LONG_PATTERN, maxLength = 19) String revision,
            @JsonProperty(required = true) String target, @JsonProperty(required = true) String selectionReason,
            @JsonProperty(required = true) @Schema(nullable = true) String targetingPolicy) {}
}
