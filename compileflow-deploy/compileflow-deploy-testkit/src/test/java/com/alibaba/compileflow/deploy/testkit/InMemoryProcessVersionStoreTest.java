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
package com.alibaba.compileflow.deploy.testkit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifactDigest;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.deploy.api.error.DeploymentErrorCode;
import com.alibaba.compileflow.deploy.api.error.DeploymentException;
import com.alibaba.compileflow.deploy.spi.store.ProcessVersionRecord;
import com.alibaba.compileflow.deploy.spi.store.PublishedVersionPageKey;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

final class InMemoryProcessVersionStoreTest {
    @Test
    void publishedCodeCatalogMatchesProviderOrderingAndLiteralPrefix() {
        InMemoryProcessVersionStore repository = new InMemoryProcessVersionStore();
        for (String code : List.of("A", "a-1", "a_1", "ab1")) {
            for (String version : List.of("v1", "v2")) {
                ProcessDefinition.Inline definition = ProcessDefinition.inline(ProcessModelType.TBBPM, code, "<flow/>");
                repository.save(ProcessVersionRecord
                    .builder()
                    .namespace("tenant")
                    .code(code)
                    .version(version)
                    .processDefinition(definition)
                    .artifactDigest(ProcessArtifactDigest.compute(definition, Map.of()))
                    .actor("test")
                    .createdAt(1L)
                    .build());
            }
        }
        assertThat(repository.listProcessCodes("tenant", null, null, 2)).containsExactly("A", "a-1");
        assertThat(repository.listProcessCodes("tenant", null, "a-1", 2)).containsExactly("a_1", "ab1");
        assertThat(repository.listProcessCodes("tenant", "a_", null, 100)).containsExactly("a_1");
        assertThat(repository.listProcessCodes("tenant", "A", null, 100)).containsExactly("A");
        assertThat(repository.listProcessCodes("other", null, null, 100)).isEmpty();
    }

    @Test
    void replayReturnsThePersistedWinnerWithoutRewritingAuditData() {
        InMemoryProcessVersionStore repository = new InMemoryProcessVersionStore();
        ProcessVersionRecord first = repository.save(version(ProcessModelType.TBBPM, "<xml/>", "first", 1L));
        ProcessVersionRecord replay = repository.save(version(ProcessModelType.TBBPM, "<xml/>", "retry", 2L));

        assertThat(replay).isSameAs(first);
        assertThat(replay.getActor()).isEqualTo("first");
        assertThat(replay.getCreatedAt()).isEqualTo(1L);
        assertThat(replay.getMetadata()).containsExactlyEntriesOf(Map.of("reason", "first"));
    }

    @Test
    void anExistingVersionCannotBeReboundToDifferentContent() {
        InMemoryProcessVersionStore repository = new InMemoryProcessVersionStore();
        repository.save(version(ProcessModelType.TBBPM, "<xml/>", "first", 1L));

        assertThatThrownBy(() -> repository.save(
                version(ProcessModelType.TBBPM, "<xml changed=\"true\"/>", "retry", 2L)))
            .isInstanceOfSatisfying(DeploymentException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DeploymentErrorCode.VERSION_CONFLICT));
    }

    @Test
    void anExistingVersionCannotBeReinterpretedAsAnotherModelType() {
        InMemoryProcessVersionStore repository = new InMemoryProcessVersionStore();
        repository.save(version(ProcessModelType.TBBPM, "<xml/>", "first", 1L));

        assertThatThrownBy(() -> repository.save(version(ProcessModelType.BPMN, "<xml/>", "retry", 2L)))
            .isInstanceOfSatisfying(DeploymentException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DeploymentErrorCode.VERSION_CONFLICT));
    }

    @Test
    void listUsesTheSameLiteralPrefixOrderingAndPaginationAsJdbc() {
        InMemoryProcessVersionStore repository = new InMemoryProcessVersionStore();
        repository.save(version("release-10", ProcessModelType.TBBPM, "<xml id=\"1\"/>", "first", 10L));
        repository.save(version("release_20", ProcessModelType.TBBPM, "<xml id=\"2\"/>", "first", 20L));
        repository.save(version("release_30", ProcessModelType.TBBPM, "<xml id=\"3\"/>", "first", 30L));

        assertThat(repository.list(ProcessRef.DEFAULT_NAMESPACE, "flow", "release_",
                new PublishedVersionPageKey(30L, "release_30"), 1))
            .extracting(version -> version.getRef().version())
            .containsExactly("release_20");
    }

    @Test
    void storeDoesNotNormalizeLiteralPrefixFilters() {
        InMemoryProcessVersionStore repository = new InMemoryProcessVersionStore();
        repository.save(version(ProcessModelType.TBBPM, "<xml/>", "first", 1L));

        assertThat(repository.list(ProcessRef.DEFAULT_NAMESPACE, "flow", " v", null, 10)).isEmpty();
        assertThat(repository.list(ProcessRef.DEFAULT_NAMESPACE, "flow", " ", null, 10)).isEmpty();
        assertThat(repository.list(ProcessRef.DEFAULT_NAMESPACE, "flow", "", null, 10)).hasSize(1);
    }

    private ProcessVersionRecord version(ProcessModelType modelType, String content, String actor, long createdAt) {
        return version("v1", modelType, content, actor, createdAt);
    }

    private ProcessVersionRecord version(String version, ProcessModelType modelType, String content, String actor,
            long createdAt) {
        return ProcessVersionRecord
            .builder()
            .namespace(ProcessRef.DEFAULT_NAMESPACE)
            .code("flow")
            .version(version)
            .processDefinition(ProcessDefinition.inline(modelType, "flow", content))
            .artifactDigest(ProcessArtifactDigest.compute(ProcessDefinition.inline(modelType, "flow", content), Map.of()))
            .metadata(Map.of("reason", actor))
            .actor(actor)
            .createdAt(createdAt)
            .build();
    }
}
