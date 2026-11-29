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

import com.alibaba.compileflow.deploy.api.ProcessDeploymentService;
import com.alibaba.compileflow.deploy.api.version.PublishedProcessCursor;
import com.alibaba.compileflow.deploy.api.version.PublishedProcessQuery;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.workbench.server.api.ApiProblemException;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Published process discovery belongs to Deploy, not the editable-draft repository.
 *
 * @author yusu
 */
@RestController
@RequestMapping("/api/published-processes")
public final class PublishedProcessController {
    private final ProcessDeploymentService deploymentService;

    public PublishedProcessController(ProcessDeploymentService deploymentService) {
        this.deploymentService = deploymentService;
    }

    /**
     * Lists published process codes without consulting editable drafts.
     *
     * @param codePrefix optional literal code prefix
     * @param cursor opaque continuation cursor
     * @param limit maximum number of codes
     * @return a bounded directory page
     */
    @GetMapping
    public PublishedProcessListResponse listPublishedProcesses(@RequestParam(required = false) String codePrefix,
            @RequestParam(required = false) String cursor,
            @Parameter(schema = @Schema(
                    implementation = Integer.class, defaultValue = "100", minimum = "1", maximum = "100")) @RequestParam(
                    defaultValue = "100") int limit) {
        PublishedProcessQuery query;
        try {
            query = new PublishedProcessQuery(ProcessRef.DEFAULT_NAMESPACE, codePrefix,
                    cursor == null ? null : new PublishedProcessCursor(cursor), limit);
        } catch (IllegalArgumentException failure) {
            throw ApiProblemException.invalidRequest(failure.getMessage());
        }
        var page = deploymentService.listPublishedProcesses(query);
        return new PublishedProcessListResponse(page.codes(),
                page.nextCursor() == null ? null : page.nextCursor().value(), page.hasMore());
    }
}
