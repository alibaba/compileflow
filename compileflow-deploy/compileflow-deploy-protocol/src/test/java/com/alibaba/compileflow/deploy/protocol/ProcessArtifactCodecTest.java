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
package com.alibaba.compileflow.deploy.protocol;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifactDigest;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifact;
import com.alibaba.compileflow.deploy.api.artifact.ProcessCallBinding;
import com.alibaba.compileflow.deploy.api.error.DeploymentErrorCode;
import com.alibaba.compileflow.deploy.api.error.DeploymentException;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class ProcessArtifactCodecTest {
    @Test
    void roundTripPreservesExactContentAndExplicitIdentity() throws Exception {
        String content = " \n<definitions/>\n";
        ProcessDefinition.Inline definition = ProcessDefinition.inline(ProcessModelType.BPMN, "code1", content);
        String digest = ProcessArtifactDigest.compute(definition, Collections.emptyMap());
        String json = ProcessArtifactCodec.artifactJson(
                new ProcessArtifact(ProcessRef.version("default", "code1", "v1"), definition, digest));

        ProcessArtifact parsed = ProcessArtifactCodec.parse(json);

        assertThat(parsed.getRef()).isEqualTo(ProcessRef.version("default", "code1", "v1"));
        assertThat(parsed.getDefinition().modelType()).isEqualTo(ProcessModelType.BPMN);
        assertThat(parsed.getDefinition().content()).isEqualTo(content);
        assertThat(parsed.getArtifactDigest()).isEqualTo(digest);
        assertThat(json).contains("\"schemaVersion\":1");
        assertThat(json).contains("\"artifactDigest\":\"" + digest + "\"");
        assertThat(json).doesNotContain("dependencies", "metadata");
    }

    @Test
    void roundTripPreservesDistinctCallSiteBindingsForTheSameCode() {
        ProcessRef.Version root = ProcessRef.version("shop", "order", "v7");
        ProcessDefinition.Inline definition =
                ProcessDefinition.inline(ProcessModelType.BPMN, root.code(), "<definitions/>");
        List<ProcessCallBinding> bindings = List.of(new ProcessCallBinding("oldPayment",
                        ProcessRef.version("shop", "payment", "v3")),
                new ProcessCallBinding("newPayment", ProcessRef.version("shop", "payment", "v4")));
        Map<String, ProcessRef.Version> targets =
                Map.of("oldPayment", bindings.get(0).target(), "newPayment", bindings.get(1).target());
        String digest = ProcessArtifactDigest.compute(definition, targets);
        ProcessArtifact artifact = new ProcessArtifact(root, definition, digest, bindings);

        ProcessArtifact parsed = ProcessArtifactCodec.parse(ProcessArtifactCodec.artifactJson(artifact));

        assertThat(parsed.getCallBindings()).containsOnlyKeys("oldPayment", "newPayment");
        assertThat(parsed.getCallBindings().get("oldPayment").target().version()).isEqualTo("v3");
        assertThat(parsed.getCallBindings().get("newPayment").target().version()).isEqualTo("v4");
        assertThat(ProcessArtifactDigest.compute(definition,
                Map.of("oldPayment", bindings.get(1).target(), "newPayment", bindings.get(0).target())))
            .isNotEqualTo(digest);
    }

    @Test
    void writerAcceptsTheLargestReadableBindingArrayAndRejectsTheNextBinding() {
        ProcessRef.Version root = ProcessRef.version("shop", "order", "v1");
        ProcessRef.Version child = ProcessRef.version("shop", "child", "v1");
        ProcessDefinition.Inline definition = ProcessDefinition.inline(ProcessModelType.TBBPM, root.code(), "<bpm/>");
        List<ProcessCallBinding> bindings =
                IntStream
            .range(0, 19_999)
            .mapToObj(index -> new ProcessCallBinding("call" + index, child))
            .toList();
        List<ProcessCallBinding> accepted = bindings.subList(0, 19_998);
        ProcessArtifact artifact = new ProcessArtifact(root, definition,
                ProcessArtifactDigest.compute(definition,
                        accepted.stream().collect(Collectors.toMap(ProcessCallBinding::callSiteId,
                                ProcessCallBinding::target))), accepted);

        assertThat(ProcessArtifactCodec.parse(ProcessArtifactCodec.artifactJson(artifact))).isEqualTo(artifact);

        ProcessArtifact excessive = new ProcessArtifact(root, definition,
                ProcessArtifactDigest.compute(definition,
                        bindings.stream().collect(Collectors.toMap(ProcessCallBinding::callSiteId,
                                ProcessCallBinding::target))), bindings);
        assertThatThrownBy(() -> ProcessArtifactCodec.artifactJson(excessive))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("resource limits");
    }

    @Test
    void publicationIdentityDoesNotChangeExecutableDigest() {
        ProcessDefinition.Inline definition = ProcessDefinition.inline(ProcessModelType.BPMN, "code1", "<definitions/>");
        String digest = ProcessArtifactDigest.compute(definition, Map.of());

        ProcessArtifact v1 = new ProcessArtifact(ProcessRef.version("shop", "code1", "v1"), definition, digest);
        ProcessArtifact v2 = new ProcessArtifact(ProcessRef.version("shop", "code1", "v2"), definition, digest);

        assertThat(v1.getRef()).isNotEqualTo(v2.getRef());
        assertThat(v1.getArtifactDigest()).isEqualTo(v2.getArtifactDigest());
    }

    @Test
    void parserRejectsMissingOrMismatchedDigest() {
        String missingDigest =
                """
            {"schemaVersion":1,"namespace":"default","code":"code1","version":"v1",
             "modelType":"BPMN","content":"<definitions/>","callBindings":[]}
            """;
        String mismatchedDigest =
                """
            {"schemaVersion":1,"namespace":"default","code":"code1","version":"v1",
             "modelType":"BPMN","content":"<definitions/>",
             "callBindings":[],
             "artifactDigest":"0000000000000000000000000000000000000000000000000000000000000000"}
            """;

        assertThatThrownBy(() -> ProcessArtifactCodec.parse(missingDigest))
            .isInstanceOfSatisfying(DeploymentException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DeploymentErrorCode.INVALID_ARGUMENT));
        assertThatThrownBy(() -> ProcessArtifactCodec.parse(mismatchedDigest))
            .isInstanceOfSatisfying(DeploymentException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DeploymentErrorCode.ARTIFACT_DIGEST_MISMATCH));
    }

    @Test
    void parserRejectsUnknownSchemaFields() {
        String digest = digest("<definitions/>");
        String valid = """
            {"schemaVersion":1,"namespace":"default","code":"code1","version":"v1",
             "modelType":"BPMN","content":"<definitions/>","artifactDigest":"%s","callBindings":[]}
            """
            .formatted(digest);

        assertThatThrownBy(() -> ProcessArtifactCodec.parse(valid.replace("\"schemaVersion\":1",
                "\"schemaVersion" + "\":2")))
            .hasMessageContaining("schemaVersion");
        assertThatThrownBy(() -> ProcessArtifactCodec.parse(valid.replace("\"schemaVersion\":1",
                "\"schemaVersion\":\"1\"")))
            .hasMessageContaining("must be an integer");
        assertThatThrownBy(() -> ProcessArtifactCodec.parse(valid.replace("\"artifactDigest\"",
                "\"unsupported\":true,\"artifactDigest\"")))
            .hasMessageContaining("unsupported field");
        assertThatThrownBy(() -> ProcessArtifactCodec.parse(valid.replace("\"artifactDigest\"",
                "\"metadata\":{},\"artifactDigest\"")))
            .hasMessageContaining("unsupported field");
    }

    @Test
    void parserRejectsDuplicateFieldsAndTrailingJson() {
        String digest = digest("<definitions/>");
        String valid = """
            {"schemaVersion":1,"namespace":"default","code":"code1","version":"v1",
             "modelType":"BPMN","content":"<definitions/>","artifactDigest":"%s","callBindings":[]}
            """
            .formatted(digest);

        assertThatThrownBy(() -> ProcessArtifactCodec.parse(valid.replace("\"schemaVersion\":1",
                "\"schemaVersion\":1,\"schemaVersion\":1")))
            .hasMessageContaining("invalid");
        assertThatThrownBy(() -> ProcessArtifactCodec.parse(valid + "{}")).hasMessageContaining("invalid");
    }

    @Test
    void serializerRejectsContentDigestMismatch() {
        String digest = digest("<other/>");

        var definition = ProcessDefinition.inline(ProcessModelType.BPMN, "code1", "<definitions/>");
        var artifact = new ProcessArtifact(ProcessRef.version("default", "code1", "v1"), definition, digest);
        assertThatThrownBy(() -> ProcessArtifactCodec.artifactJson(artifact))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("does not match");
    }

    @Test
    void parserRejectsInvalidJsonWithTypedDeploymentError() {
        assertThatThrownBy(() -> ProcessArtifactCodec.parse("not-json"))
            .isInstanceOfSatisfying(DeploymentException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DeploymentErrorCode.INVALID_ARGUMENT));
    }

    private static String digest(String content) {
        return ProcessArtifactDigest.compute(ProcessDefinition.inline(ProcessModelType.BPMN, "code1", content),
                Collections.emptyMap());
    }
}
