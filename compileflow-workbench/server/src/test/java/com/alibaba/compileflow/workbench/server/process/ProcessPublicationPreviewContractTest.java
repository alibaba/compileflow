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

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.alibaba.compileflow.engine.ProcessModelType;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest
@ActiveProfiles("test")
@Timeout(45)
class ProcessPublicationPreviewContractTest {
    private static final String PREVIEW = "publication-preview";
    private static final String KEY = "preview-test";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final String code = "quote." + UUID.randomUUID();
    private final String child = "price." + UUID.randomUUID();
    @Autowired
    private ProcessController controller;
    @Autowired
    private PublishedProcessVersionController published;
    private MockMvc http;

    @BeforeEach
    void setUp(@Autowired WebApplicationContext context) {
        http = MockMvcBuilders.webAppContextSetup(context).build();
    }

    @Test
    void proposedArtifactMatchesThePublishedWinnerAndRepeatedChecksNeverPublish() throws Exception {
        var price = create(child, "");
        var childVersion = controller
            .publishProcess(child, "child-key", new PublishProcessRequest(null, price.revision()))
            .getBody()
            .version();
        var draft = create(code, "version=\"" + childVersion + "\"");
        var first = check(draft, PREVIEW, "change")
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.alreadyPublished").value(false))
            .andExpect(jsonPath("$.processCode").value(code))
            .andExpect(jsonPath("$.revision").value(draft.revision()))
            .andExpect(jsonPath("$.xmlContent").doesNotExist())
            .andExpect(jsonPath("$.callBindings[0].callSiteId").value("priceOrder"))
            .andExpect(jsonPath("$.callBindings[0].processCode").value(child))
            .andExpect(jsonPath("$.callBindings[0].version").value(childVersion))
            .andReturn()
            .getResponse()
            .getContentAsByteArray();
        assertThat(check(draft, PREVIEW, "change")
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsByteArray())
            .isEqualTo(first);
        assertThat(versions()).isEmpty();
        var preview = JSON.readValue(first, ProcessPublicationPreviewResponse.class);
        check(draft, "publish", "change").andExpect(status().isOk()).andExpect(jsonPath("$.version")
            .value(preview.version()));
        var actual = published.getPublishedProcessVersion(code, preview.version());
        assertThat(actual.artifactDigest()).isEqualTo(preview.artifactDigest());
        assertThat(actual.callBindings()).isEqualTo(preview.callBindings());
        check(draft, PREVIEW, "change").andExpect(status().isOk()).andExpect(jsonPath("$.alreadyPublished").value(true));
        check(draft, PREVIEW, "other")
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("IDEMPOTENCY_CONFLICT"));
        assertThat(versions()).hasSize(1);
    }

    @Test
    void rootPreflightCanPassWhileExactPublicationBindingIsMissing() throws Exception {
        var local = create(code, "classpath=\"private/price.bpm\"");
        assertThat(controller
            .preflightProcessDefinition(new ProcessPreflightRequest(code, local.type(), local.xml()))
            .getBody()
            .overallStatus())
            .isEqualTo(PreflightReportResponse.OverallStatus.PASS);
        var result = check(local, PREVIEW, "")
            .andExpect(status().isUnprocessableContent())
            .andExpect(jsonPath("$.code").value("PUBLICATION_EXACT_VERSION_REQUIRED"))
            .andExpect(jsonPath("$.nodeId").value("priceOrder"))
            .andExpect(jsonPath("$.revision").value(local.revision()))
            .andReturn()
            .getResponse()
            .getContentAsString();
        assertThat(result).doesNotContain("private/price.bpm", "<bpm");
        var next = controller
            .updateProcess(code,
                    new UpdateProcessRequest("Quote",
                            local.xml().replace("classpath=\"private/price.bpm\"", "version=\"missing\""), null,
                            List.of(), local.revision()))
            .getBody();
        check(local, PREVIEW, "")
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("PROCESS_REVISION_CONFLICT"));
        check(next, PREVIEW, "")
            .andExpect(status().isUnprocessableContent())
            .andExpect(jsonPath("$.code").value("PUBLICATION_DEPENDENCY_NOT_FOUND"))
            .andExpect(jsonPath("$.processCode").value(code))
            .andExpect(jsonPath("$.nodeId").value("priceOrder"))
            .andExpect(jsonPath("$.dependencyCode").value(child))
            .andExpect(jsonPath("$.dependencyVersion").value("missing"));
        assertThat(versions()).isEmpty();
        assertThat(controller.getProcess(code).getBody().revision()).isEqualTo(next.revision());
    }

    private ProcessDefinitionResponse create(String id, String selector) {
        String call = selector.isEmpty()
                ? ""
                : """
                <bpmCall id="priceOrder" code="%s" %s><transition to="end"/></bpmCall>
                """
            .formatted(child, selector);
        String xml = """
                <bpm code="%s">
                  <start id="start"><transition to="%s"/></start>
                  %s
                  <end id="end"/>
                </bpm>
                """
            .formatted(id, selector.isEmpty() ? "end" : "priceOrder", call);
        return controller
            .createProcess(new CreateProcessRequest(id, "Quote", ProcessModelType.TBBPM, xml, null, List.of()))
            .getBody();
    }

    private List<ProcessVersionResponse> versions() {
        return controller.getProcessVersions(code, null, null, 20).getBody().data();
    }

    private ResultActions check(ProcessDefinitionResponse draft, String operation, String changelog) throws Exception {
        return http.perform(post("/api/processes/{code}/{operation}", code, operation)
            .header("Idempotency-Key", KEY)
            .contentType(MediaType.APPLICATION_JSON)
            .content(JSON.writeValueAsBytes(Map.of("expectedRevision", draft.revision(), "changelog", changelog))));
    }
}
