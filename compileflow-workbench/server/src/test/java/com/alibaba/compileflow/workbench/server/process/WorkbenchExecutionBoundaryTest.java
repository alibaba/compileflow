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
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessEngineFactory;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightReport;
import org.junit.jupiter.api.Test;

class WorkbenchExecutionBoundaryTest {
    @Test
    void validDurableTimerIsNotAdvertisedAsPublishableByTheImmediateServer() {
        String xml =
                """
            <bpm code="durable.timer">
              <start id="start" g="0,0,32,32"><transition to="cooldown"/></start>
              <timerTask id="cooldown" duration="PT5M" g="80,0,100,40"><transition to="end"/></timerTask>
              <end id="end" g="220,0,32,32"/>
            </bpm>
            """;
        try (ProcessEngine engine = ProcessEngineFactory.create(ProcessEngineConfig.builder().build())) {
            var report =
                    new ProcessDefinitionPreflightService(engine)
                .preflight("durable.timer", ProcessModelType.TBBPM, xml);
            assertThat(report.getOverallStatus()).isEqualTo(ProcessPreflightReport.OverallStatus.FAIL);
            assertThat(report.getItems())
                .anySatisfy(item -> {
                    assertThat(item.getType()).isEqualTo(ProcessPreflightReport.ItemType.LINT);
                    assertThat(item.getStatus()).isEqualTo(ProcessPreflightReport.ItemStatus.PASS);
                })
                .anySatisfy(item -> {
                    assertThat(item.getType()).isEqualTo(ProcessPreflightReport.ItemType.RUNTIME_CHECK);
                    assertThat(item.getStatus()).isEqualTo(ProcessPreflightReport.ItemStatus.FAIL);
                });
        }
    }
}
