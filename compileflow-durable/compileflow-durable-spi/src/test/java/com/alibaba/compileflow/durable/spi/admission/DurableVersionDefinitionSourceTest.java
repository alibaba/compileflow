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
package com.alibaba.compileflow.durable.spi.admission;

import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import org.junit.jupiter.api.Test;
import java.util.IdentityHashMap;
import java.util.Map;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DurableVersionDefinitionSourceTest {
    @Test
    void rejectsDuplicateCallSitesBeforeCreatingSnapshot() {
        Map<String, ProcessRef.Version> bindings = new IdentityHashMap<>();
        bindings.put(new String("call"), ProcessRef.version("default", "child", "v1"));
        bindings.put(new String("call"), ProcessRef.version("default", "child", "v2"));
        var definition = ProcessDefinition.inline(ProcessModelType.TBBPM, "parent", "<bpm/>");
        assertThatThrownBy(() -> new DurableVersionDefinitionSource.VersionDefinition(definition, bindings))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("duplicate call site");
    }
}
