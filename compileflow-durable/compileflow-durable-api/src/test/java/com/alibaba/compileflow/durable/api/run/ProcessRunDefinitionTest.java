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
package com.alibaba.compileflow.durable.api.run;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.engine.ProcessAliasTarget;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import org.junit.jupiter.api.Test;

class ProcessRunDefinitionTest {
    private static final ProcessRunId RUN_ID = new ProcessRunId("d607e6a9-e5ae-4c3e-8249-ae97f8764de8");
    private static final String DIGEST = "a".repeat(64);
    private static final String XML = "\n<flow code=\"approval\"><!-- private source --></flow>\n";

    @Test
    void preservesSourceAndTheExistingProjectionShape() {
        ProcessRunDefinition definition = definition(null, null);

        assertThat(definition.runId()).isEqualTo(RUN_ID);
        assertThat(definition.processVersion()).isNull();
        assertThat(definition.aliasOrigin()).isNull();
        assertThat(definition.content()).isEqualTo(XML);
        assertThat(definition.toString()).doesNotContain(XML, "private source");
        assertThat(ProcessRunDefinition.class.getRecordComponents())
            .extracting(component -> component.getName())
            .containsExactly("runId", "namespace", "processCode", "processVersion", "modelType", "definitionDigest",
                    "content", "aliasOrigin");
        assertThat(ProcessRunDefinition.AliasOrigin.class.getRecordComponents())
            .extracting(component -> component.getName())
            .containsExactly("alias", "revision", "target", "selectionReason", "targetingPolicy");
    }

    @Test
    void preservesFrozenAliasAttributionWithAnExactVersion() {
        ProcessRunDefinition.AliasOrigin origin = new ProcessRunDefinition.AliasOrigin("production", 7,
                ProcessAliasTarget.CANDIDATE, "TARGETING", "internal-users");

        assertThat(definition("3", origin).aliasOrigin()).isSameAs(origin);
        assertThatThrownBy(() -> definition(null, origin))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("exact version");
        assertThat(new ProcessRunDefinition.AliasOrigin("production", 7, ProcessAliasTarget.STABLE, "STABLE_ONLY", null)
            .targetingPolicy())
            .isNull();
    }

    @Test
    void rejectsMalformedIdentityDigestAndMissingSource() {
        assertThatThrownBy(() -> new ProcessRunDefinition(null, "sales", "approval", null, ProcessModelType.BPMN, DIGEST,
                XML, null))
            .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new ProcessRunDefinition(RUN_ID, " sales", "approval", null, ProcessModelType.BPMN,
                DIGEST, XML, null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ProcessRunDefinition(RUN_ID, "sales", "approval",
                ProcessRef.version("other", "approval", "3"), ProcessModelType.BPMN, DIGEST, XML, null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ProcessRunDefinition(RUN_ID, "sales", "approval", null, ProcessModelType.BPMN,
                DIGEST.toUpperCase(), XML, null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ProcessRunDefinition(RUN_ID, "sales", "approval", null, ProcessModelType.BPMN,
                DIGEST, "\n ", null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ProcessRunDefinition(RUN_ID, "sales", "approval", null, null, DIGEST, XML, null))
            .isInstanceOf(NullPointerException.class);
    }

    @Test
    void rejectsMalformedAliasAttribution() {
        assertThatThrownBy(() -> new ProcessRunDefinition.AliasOrigin(" production", 1, ProcessAliasTarget.STABLE,
                "STABLE_ONLY", null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ProcessRunDefinition.AliasOrigin("production", 0, ProcessAliasTarget.STABLE,
                "STABLE_ONLY", null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ProcessRunDefinition.AliasOrigin("production", 1, null, "STABLE_ONLY", null))
            .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new ProcessRunDefinition.AliasOrigin("production", 1, ProcessAliasTarget.STABLE, "",
                null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ProcessRunDefinition.AliasOrigin("production", 1, ProcessAliasTarget.CANDIDATE,
                "TARGETING", "InternalUsers"))
            .isInstanceOf(IllegalArgumentException.class);
    }

    private static ProcessRunDefinition definition(String version, ProcessRunDefinition.AliasOrigin origin) {
        return new ProcessRunDefinition(RUN_ID, "sales", "approval",
                version == null ? null : ProcessRef.version("sales", "approval", version), ProcessModelType.BPMN, DIGEST,
                XML, origin);
    }
}
