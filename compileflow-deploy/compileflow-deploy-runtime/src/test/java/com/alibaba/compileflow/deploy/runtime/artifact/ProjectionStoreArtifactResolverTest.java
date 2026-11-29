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
package com.alibaba.compileflow.deploy.runtime.artifact;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.deploy.api.error.DeploymentErrorCode;
import com.alibaba.compileflow.deploy.api.error.DeploymentException;
import java.util.List;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifactDigest;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifact;
import com.alibaba.compileflow.deploy.protocol.ProcessArtifactKeys;
import com.alibaba.compileflow.deploy.protocol.ProcessArtifactCodec;
import com.alibaba.compileflow.deploy.testkit.InMemoryDeploymentProjectionStore;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ProjectionStoreArtifactResolverTest {
    private static final Duration OPERATION_TIMEOUT = Duration.ofSeconds(1);

    @Test
    void distinguishesAbsentProjectionFromCorruptExistingContent() throws Exception {
        var store = new InMemoryDeploymentProjectionStore();
        String prefix = "compileflow.process.";
        var ref = ProcessRef.version("default", "demo.flow", "v1");
        String key = ProcessArtifactKeys.versioned(prefix, ref.namespace(), ref.code(), ref.version());
        var resolver = new ProjectionStoreArtifactResolver(store, prefix, OPERATION_TIMEOUT);

        assertThatThrownBy(() -> resolver.resolve(ref))
            .isInstanceOfSatisfying(DeploymentException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DeploymentErrorCode.VERSION_NOT_FOUND));
        String previous = null;
        for (String corrupt : List.of("", " \t\n", "not-json")) {
            assertThat(store.compareAndSet(key, previous, corrupt, "application/json", OPERATION_TIMEOUT)).isTrue();
            assertThatThrownBy(() -> resolver.resolve(ref))
                .isInstanceOfSatisfying(DeploymentException.class, failure -> assertThat(failure.getErrorCode())
                    .isEqualTo(DeploymentErrorCode.INVALID_ARGUMENT));
            previous = corrupt;
        }
    }

    @Test
    void shouldResolveContentAndDigestFromProjectionStorePayload() throws Exception {
        InMemoryDeploymentProjectionStore ch = new InMemoryDeploymentProjectionStore();
        String prefix = "compileflow.process.";
        ProcessRef.Version key = ProcessRef.version("default", "demo.flow", "v1");
        String contentKey = ProcessArtifactKeys.versioned(prefix, key.namespace(), key.code(), key.version());

        String content = "<definitions/>";
        var definition = ProcessDefinition.inline(ProcessModelType.BPMN, key.code(), content);
        String digest = ProcessArtifactDigest.compute(definition, Map.of());
        String payload = ProcessArtifactCodec.artifactJson(new ProcessArtifact(key, definition, digest));
        assertThat(ch.compareAndSet(contentKey, null, payload, "json", OPERATION_TIMEOUT)).isTrue();

        ProjectionStoreArtifactResolver resolver = new ProjectionStoreArtifactResolver(ch, prefix, OPERATION_TIMEOUT);
        ProcessArtifact artifact = resolver.resolve(key);
        assertThat(artifact).isNotNull();
        assertThat(artifact.getRef().code()).isEqualTo("demo.flow");
        assertThat(artifact.getRef().version()).isEqualTo("v1");
        assertThat(artifact.getDefinition().modelType()).isEqualTo(ProcessModelType.BPMN);
        assertThat(artifact.getDefinition().content()).isEqualTo(content);
        assertThat(artifact.getArtifactDigest()).isEqualTo(digest);
    }
}
