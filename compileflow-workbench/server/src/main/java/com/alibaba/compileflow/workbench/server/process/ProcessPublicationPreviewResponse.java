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

import com.alibaba.compileflow.deploy.api.version.ProcessPublicationPreview;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.Objects;

/**
 * Read-only review of one saved draft. No source, storage metadata or delivery state.
 *
 * @author yusu
 */
public record ProcessPublicationPreviewResponse(@JsonProperty(required = true) String processCode,
        @JsonProperty(required = true) @Schema(format = "uuid") String revision,
        @JsonProperty(required = true) String version, @JsonProperty(required = true) String artifactDigest,
        @JsonProperty(required = true) List<PublishedProcessCallBindingResponse> callBindings,
        @JsonProperty(required = true) boolean alreadyPublished) {
    public ProcessPublicationPreviewResponse {
        Objects.requireNonNull(processCode, "processCode");
        ProcessDraftRevision.require(revision);
        Objects.requireNonNull(version, "version");
        Objects.requireNonNull(artifactDigest, "artifactDigest");
        callBindings = List.copyOf(callBindings);
    }

    static ProcessPublicationPreviewResponse from(ProcessPublicationPreview preview, String revision) {
        return new ProcessPublicationPreviewResponse(preview.ref().code(), revision, preview.ref().version(),
                preview.artifactDigest(),
                preview.callBindings().stream().map(PublishedProcessCallBindingResponse::from).toList(),
                preview.alreadyPublished());
    }
}
