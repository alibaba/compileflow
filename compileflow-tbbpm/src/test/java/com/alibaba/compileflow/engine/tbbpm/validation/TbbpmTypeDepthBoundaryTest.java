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
package com.alibaba.compileflow.engine.tbbpm.validation;

import static org.assertj.core.api.Assertions.assertThat;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessEngineFactory;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.config.ProcessDefinitionConfig;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightOptions;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightReport;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class TbbpmTypeDepthBoundaryTest {
    @Test
    void fastPreflightReportsExcessiveTypeNestingWithinTheDefinitionByteLimit() {
        String code = "test.type.depth.boundary";
        String type = "java.util.List<".repeat(6000) + "String" + ">".repeat(6000);
        String xml = """
            <bpm code="%s">
                <var name="value" dataType="%s" inOutType="param"/>
                <start id="start"><transition to="end"/></start>
                <end id="end"/>
            </bpm>
            """
            .formatted(code, type.replace("<", "&lt;").replace(">", "&gt;"));
        assertThat(xml.getBytes(StandardCharsets.UTF_8).length).isLessThan(ProcessDefinitionConfig
            .defaults()
            .getMaxBytes());
        ProcessDefinition definition = ProcessDefinition.inline(ProcessModelType.TBBPM, code, xml);

        try (ProcessEngine engine = ProcessEngineFactory.create()) {
            ProcessPreflightReport report = engine.tooling().preflight(definition, ProcessPreflightOptions.fast());

            assertThat(report.getOverallStatus()).isEqualTo(ProcessPreflightReport.OverallStatus.FAIL);
            assertThat(report.getItems())
                .singleElement()
                .satisfies(item -> {
                    assertThat(item.getType()).isEqualTo(ProcessPreflightReport.ItemType.LINT);
                    assertThat(item.getStatus()).isEqualTo(ProcessPreflightReport.ItemStatus.FAIL);
                    assertThat(item.getMessage()).contains("unsupported dataType", "Generic type nesting exceeds");
                });
        }
    }
}
