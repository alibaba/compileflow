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
package com.alibaba.compileflow.deploy.api.artifact;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ProcessArtifactDigestTest {
    @Test
    void rejectsDuplicateCallSiteIdsBeforeComputingAnArtifactIdentity() {
        var definition = ProcessDefinition.inline(ProcessModelType.TBBPM, "order", "<bpm/>");
        Map<String, ProcessRef.Version> bindings = new IdentityHashMap<>();
        bindings.put(new String("charge"), ProcessRef.version("orders", "charge", "v1"));
        bindings.put(new String("charge"), ProcessRef.version("orders", "charge", "v2"));
        assertThat(bindings).hasSize(2);
        assertThatIllegalArgumentException()
            .isThrownBy(() -> ProcessArtifactDigest.compute(definition, bindings))
            .withMessageContaining("unique callSiteId");
    }

    @Test
    void freezesV1EncodingSortedBindingsAndExactDefinitionBytes() {
        String source = """
                <bpm code="order">流程</bpm>
                """;
        ProcessDefinition.Inline definition = ProcessDefinition.inline(ProcessModelType.TBBPM, "order", source);
        Map<String, ProcessRef.Version> bindings = new LinkedHashMap<>();
        bindings.put("调用", ProcessRef.version("orders", "charge", "v2"));
        bindings.put("a-call", ProcessRef.version("shipping", "dispatch", "v1"));

        String digest = ProcessArtifactDigest.compute(definition, bindings);
        // Independently computed SHA-256 over four-byte big-endian length-prefixed UTF-8 fields.
        assertThat(digest).isEqualTo("19318b8c5f23c35834fbb93890cb16b1ae4709462ff17d14e89a4694e168a793");

        Map<String, ProcessRef.Version> reordered = new LinkedHashMap<>();
        reordered.put("a-call", bindings.get("a-call"));
        reordered.put("调用", bindings.get("调用"));
        assertThat(ProcessArtifactDigest.compute(definition, reordered)).isEqualTo(digest);

        bindings.put("调用", ProcessRef.version("orders", "charge", "v3"));
        assertThat(ProcessArtifactDigest.compute(definition, bindings)).isNotEqualTo(digest);
        ProcessDefinition.Inline withoutTrailingNewline =
                ProcessDefinition.inline(ProcessModelType.TBBPM, definition.code(), definition
                            .content()
                            .stripTrailing());
        assertThat(ProcessArtifactDigest.compute(withoutTrailingNewline, reordered)).isNotEqualTo(digest);
    }
}
