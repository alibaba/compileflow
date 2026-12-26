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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifactDigest;
import com.alibaba.compileflow.deploy.api.artifact.ProcessCallBinding;
import com.alibaba.compileflow.deploy.api.release.ReleaseMetadataKeys;
import com.alibaba.compileflow.deploy.spi.store.DeployStore;
import com.alibaba.compileflow.deploy.spi.store.ProcessVersionRecord;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.workbench.server.api.ApiProblemException;
import com.alibaba.compileflow.workbench.server.web.ApiExceptionHandler;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class PublishedProcessVersionControllerTest {
    private static ProcessVersionRecord record(String code, String version, Map<String, String> metadata) {
        var definition = ProcessDefinition.inline(ProcessModelType.TBBPM, code,
                "<bpm code=\"" + code + "\"><start id=\"s\"><transition to=\"e\"/></start><end id=\"e\"/></bpm>");
        var child = ProcessRef.version("default", "child.flow", "child-v1");
        return ProcessVersionRecord
            .builder()
            .namespace("default")
            .code(code)
            .version(version)
            .processDefinition(definition)
            .artifactDigest(ProcessArtifactDigest.compute(definition, Map.of("child", child)))
            .callBindings(List.of(new ProcessCallBinding("child", child)))
            .metadata(metadata)
            .actor("publisher")
            .createdAt(Instant.parse("2026-12-01T00:00:00Z").toEpochMilli())
            .build();
    }

    @Test
    void readsExactArtifactAndProvenanceWithoutDraftsAliasesOrRuntimeOperations() {
        var store = mock(DeployStore.class);
        var published = record("published.flow", "v1",
                Map.of(PublicationMetadataKeys.SOURCE_REVISION, "draft-revision", ReleaseMetadataKeys.CHANGELOG,
                        "Reviewed release"));
        when(store.find("default", "published.flow", "v1")).thenReturn(Optional.of(published));

        var response = new PublishedProcessVersionController(store).getPublishedProcessVersion("published.flow", "v1");

        assertThat(response.processCode()).isEqualTo("published.flow");
        assertThat(response.version()).isEqualTo("v1");
        assertThat(response.modelType()).isEqualTo(ProcessModelType.TBBPM);
        assertThat(response.xmlContent()).isEqualTo(published.getProcessDefinition().content());
        assertThat(response.artifactDigest()).isEqualTo(published.getArtifactDigest());
        assertThat(response.sourceRevision()).isEqualTo("draft-revision");
        assertThat(response.changelog()).isEqualTo("Reviewed release");
        assertThat(response.publishedBy()).isEqualTo("publisher");
        assertThat(response.createdAt()).isEqualTo("2026-12-01T00:00:00Z");
        assertThat(response.callBindings())
            .containsExactly(new PublishedProcessCallBindingResponse("child", "default", "child.flow", "child-v1"));
        verify(store).find("default", "published.flow", "v1");
        verifyNoMoreInteractions(store);
    }

    @Test
    void sdkPublicationHasNoInventedDraftRevisionOrReleaseNote() throws Exception {
        var store = mock(DeployStore.class);
        var published = record("sdk.flow", "opaque-v1", Map.of());
        when(store.find("default", "sdk.flow", "opaque-v1")).thenReturn(Optional.of(published));
        var mvc = MockMvcBuilders
            .standaloneSetup(new PublishedProcessVersionController(store))
            .setControllerAdvice(new ApiExceptionHandler())
            .build();
        mvc
            .perform(get("/api/published-processes/sdk.flow/versions/opaque-v1"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.processCode").value("sdk.flow"))
            .andExpect(jsonPath("$.xmlContent").value(published.getProcessDefinition().content()))
            .andExpect(jsonPath("$.artifactDigest").value(published.getArtifactDigest()))
            .andExpect(jsonPath("$.sourceRevision").doesNotExist())
            .andExpect(jsonPath("$.changelog").doesNotExist())
            .andExpect(jsonPath("$.callBindings[0].version").value("child-v1"));
    }

    @Test
    void missingVersionReturnsNotFoundWithoutFallingBackToDraftOrAlias() throws Exception {
        var store = mock(DeployStore.class);
        when(store.find("default", "published.flow", "missing")).thenReturn(Optional.empty());
        var mvc = MockMvcBuilders
            .standaloneSetup(new PublishedProcessVersionController(store))
            .setControllerAdvice(new ApiExceptionHandler())
            .build();
        mvc.perform(get("/api/published-processes/published.flow/versions/missing")).andExpect(status().isNotFound());
        verify(store).find("default", "published.flow", "missing");
        verifyNoMoreInteractions(store);
    }

    @Test
    void rejectsInvalidHttpIdentitiesBeforeReadingStorage() throws Exception {
        var store = mock(DeployStore.class);
        var mvc = MockMvcBuilders
            .standaloneSetup(new PublishedProcessVersionController(store))
            .setControllerAdvice(new ApiExceptionHandler())
            .build();
        mvc
            .perform(get("/api/published-processes/{code}/versions/{version}", "invalid code", "v1"))
            .andExpect(status().isBadRequest());
        mvc
            .perform(get("/api/published-processes/{code}/versions/{version}", "published.flow", "invalid version"))
            .andExpect(status().isBadRequest());
        verifyNoInteractions(store);
    }

    @Test
    void failsClosedWhenAuthorityReturnsAnotherCoordinate() {
        var store = mock(DeployStore.class);
        when(store.find("default", "published.flow", "v1")).thenReturn(Optional.of(
                record("published.flow", "v2", Map.of())));
        var controller = new PublishedProcessVersionController(store);
        assertThatThrownBy(() -> controller.getPublishedProcessVersion("published.flow", "v1"))
            .isInstanceOf(ApiProblemException.class)
            .satisfies(failure -> assertThat(((ApiProblemException) failure).getStatusCode().value()).isEqualTo(500));
    }
}
