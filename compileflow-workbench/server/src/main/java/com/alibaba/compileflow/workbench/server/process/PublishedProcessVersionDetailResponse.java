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
package com.alibaba.compileflow.workbench.server.process;

import com.alibaba.compileflow.deploy.api.release.ReleaseMetadataKeys;
import com.alibaba.compileflow.deploy.spi.store.ProcessVersionRecord;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * Exact immutable publication content and its publication provenance.
 *
 * @author yusu
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record PublishedProcessVersionDetailResponse(@JsonProperty(required = true) String processCode,
        @JsonProperty(required = true) String version, @JsonProperty(required = true) ProcessModelType modelType,
        @JsonProperty(required = true) String xmlContent, @JsonProperty(required = true) String artifactDigest,
        @JsonProperty(required = true) String createdAt, @JsonProperty(required = true) String publishedBy,
        String sourceRevision, String changelog,
        @JsonProperty(required = true) List<PublishedProcessCallBindingResponse> callBindings) {
    public PublishedProcessVersionDetailResponse {
        Objects.requireNonNull(processCode, "processCode");
        Objects.requireNonNull(version, "version");
        Objects.requireNonNull(modelType, "modelType");
        Objects.requireNonNull(xmlContent, "xmlContent");
        Objects.requireNonNull(artifactDigest, "artifactDigest");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(publishedBy, "publishedBy");
        callBindings = List.copyOf(callBindings);
    }

    static PublishedProcessVersionDetailResponse from(ProcessVersionRecord record) {
        return new PublishedProcessVersionDetailResponse(record.getCode(), record.getVersion(), record.getModelType(),
                record.getProcessDefinition().content(), record.getArtifactDigest(),
                Instant.ofEpochMilli(record.getCreatedAt()).toString(), record.getActor(),
                record.getMetadata().get(PublicationMetadataKeys.SOURCE_REVISION),
                record.getMetadata().get(ReleaseMetadataKeys.CHANGELOG),
                record.getCallBindings().stream().map(PublishedProcessCallBindingResponse::from).toList());
    }
}
