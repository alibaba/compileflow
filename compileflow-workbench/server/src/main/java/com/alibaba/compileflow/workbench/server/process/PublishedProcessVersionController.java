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

import com.alibaba.compileflow.deploy.spi.store.DeployStore;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.workbench.server.api.ApiProblemException;
import java.util.Objects;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Reads exact publication content from the same authority that owns deployment state.
 *
 * @author yusu
 */
@RestController
@RequestMapping("/api/published-processes/{code}/versions")
public final class PublishedProcessVersionController {
    private final DeployStore store;

    public PublishedProcessVersionController(DeployStore store) {
        this.store = Objects.requireNonNull(store, "store");
    }

    /**
     * Reads a published definition without consulting drafts or preparing any runtime.
     */
    @GetMapping("/{version}")
    public PublishedProcessVersionDetailResponse getPublishedProcessVersion(@PathVariable String code,
            @PathVariable String version) {
        ProcessRef.Version ref;
        try {
            ref = ProcessRef.version(ProcessRef.DEFAULT_NAMESPACE, code, version);
        } catch (IllegalArgumentException invalid) {
            throw ApiProblemException.invalidRequest(invalid.getMessage());
        }
        var record = store
            .find(ref.namespace(), ref.code(), ref.version())
            .orElseThrow(() -> ApiProblemException.notFound("Published process version not found"));
        if (!ref.equals(record.getRef())) {
            throw ApiProblemException.internalError("Published process version identity does not match");
        }
        return PublishedProcessVersionDetailResponse.from(record);
    }
}
