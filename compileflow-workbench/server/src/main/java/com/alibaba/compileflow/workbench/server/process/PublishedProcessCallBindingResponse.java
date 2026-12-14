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

import com.alibaba.compileflow.deploy.api.artifact.ProcessCallBinding;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.Objects;

/**
 * An exact immutable child version bound to a published call site.
 *
 * @author yusu
 */
public record PublishedProcessCallBindingResponse(@JsonProperty(required = true) String callSiteId,
        @JsonProperty(required = true) String namespace, @JsonProperty(required = true) String processCode,
        @JsonProperty(required = true) String version) {
    public PublishedProcessCallBindingResponse {
        Objects.requireNonNull(callSiteId, "callSiteId");
        Objects.requireNonNull(namespace, "namespace");
        Objects.requireNonNull(processCode, "processCode");
        Objects.requireNonNull(version, "version");
    }

    static PublishedProcessCallBindingResponse from(ProcessCallBinding binding) {
        var target = binding.target();
        return new PublishedProcessCallBindingResponse(binding.callSiteId(), target.namespace(), target.code(),
                target.version());
    }
}
