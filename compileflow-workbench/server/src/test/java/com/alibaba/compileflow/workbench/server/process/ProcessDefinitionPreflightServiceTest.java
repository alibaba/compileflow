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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.durable.api.DurableProcessTooling;
import com.alibaba.compileflow.durable.api.DurableProcessEngine;
import com.alibaba.compileflow.durable.api.error.DurableErrorCode;
import com.alibaba.compileflow.durable.api.error.DurableProcessException;
import com.alibaba.compileflow.durable.runtime.DurableProcessEngineConfig;
import com.alibaba.compileflow.durable.runtime.DurableProcessEngineFactory;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessEngineFactory;
import com.alibaba.compileflow.engine.ProcessTooling;
import static org.mockito.Mockito.when;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightOptions;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightReport;
import com.alibaba.compileflow.workbench.server.config.WorkbenchExecutionProperties;
import com.alibaba.compileflow.workbench.server.durable.DurableRequestLimits;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

public class ProcessDefinitionPreflightServiceTest {
    public interface Mailer {
        void send(String to, String body);
    }

    @Test
    void preflightChecksBeanParameterNamesFromTheDeclaredInterface() {
        String code = "mail.preflight";
        String xml = """
                <bpm code="mail.preflight">
                  <start id="s"><transition to="mail"/></start>
                  <autoTask id="mail">
                    <action type="bean" bean="mailer" class="%s" method="send">
                      <input target="body" value="Hello" dataType="java.lang.String"/>
                      <input target="to" value="a@example.org" dataType="java.lang.String"/>
                    </action>
                    <transition to="e"/>
                  </autoTask>
                  <end id="e"/>
                </bpm>
                """
            .formatted(Mailer.class.getName());
        try (ProcessEngine engine = ProcessEngineFactory.create()) {
            var service = new ProcessDefinitionPreflightService(engine);
            var report = service.preflight(code, ProcessModelType.TBBPM, xml);
            assertThat(report.overallStatus()).isEqualTo(PreflightReportResponse.OverallStatus.PASS);
            assertThat(report.items().get(1).message()).contains("root definition only");
            String unknownTarget = xml.replace("target=\"to\"", "target=\"recipient\"");
            assertThat(service.preflight(code, ProcessModelType.TBBPM, unknownTarget).overallStatus())
                .isEqualTo(PreflightReportResponse.OverallStatus.FAIL);
        }
    }

    @Test
    void durablePreflightChecksWaitDeadlinesAndAllowsOutputsWithoutAOutcomeVariable() {
        String xml =
                """
                <bpm code="wait.preflight">
                  <var name="approved" dataType="java.lang.Boolean" inOutType="inner"/>
                  <start id="s"><transition to="ack"/></start>
                  <waitTask id="ack" %s>
                    <output source="decision" target="approved"/>
                    <transition to="e"/>
                  </waitTask>
                  <end id="e"/>
                </bpm>
                """;
        var policy = new WorkbenchExecutionProperties(WorkbenchExecutionProperties.Target.DURABLE,
                WorkbenchExecutionProperties.Environment.PREVIEW, true, true, false, 1, 1, 1, 1);
        var config = DurableProcessEngineConfig.builder(mock(DurableStore.class)).build();
        try (var durable = DurableProcessEngineFactory.create(config)) {
            var beans = new StaticListableBeanFactory();
            beans.addBean("durable", durable);
            var service = new ProcessDefinitionPreflightService(mock(ProcessEngine.class),
                    beans.getBeanProvider(DurableProcessEngine.class), policy, new DurableRequestLimits(policy));
            assertThat(service
                .preflight("wait.preflight", ProcessModelType.TBBPM, xml.formatted("timeout=\"PT24H\""))
                .overallStatus())
                .isEqualTo(PreflightReportResponse.OverallStatus.PASS);
            for (String invalid :
                    List.of("timeout=\"PT24H\" deadlineAt=\"2030-01-01T00:00:00Z\"",
                            "deadlineAt=\"2030-01-01T00:00:00\"", "deadlineAt=\"2030-01-01T00:00:00.000001Z\"")) {
                assertThat(service
                    .preflight("wait.preflight", ProcessModelType.TBBPM, xml.formatted(invalid))
                    .overallStatus())
                    .as(invalid)
                    .isEqualTo(PreflightReportResponse.OverallStatus.FAIL);
            }
        }
    }

    @Test
    void durablePreflightKeepsSharedFieldDiagnosticsEvenAtTheNodeLimit() {
        var policy = new WorkbenchExecutionProperties(WorkbenchExecutionProperties.Target.DURABLE,
                WorkbenchExecutionProperties.Environment.PREVIEW, true, true, false, 1, 1, 1, 1);
        var store = mock(DurableStore.class);
        try (var durable = DurableProcessEngineFactory.create(DurableProcessEngineConfig.builder(store).build())) {
            var beans = new StaticListableBeanFactory();
            beans.addBean("durable", durable);
            var service = new ProcessDefinitionPreflightService(mock(ProcessEngine.class),
                    beans.getBeanProvider(DurableProcessEngine.class), policy, new DurableRequestLimits(policy));
            String id = "🚚".repeat(512);
            String xml = """
                    <bpm code="root">
                      <start id="s"><transition to="%1$s"/></start>
                      <bpmCall id="%1$s" code="child" version="v1">
                        <input source="(privateVariable)" target="arg"/>
                        <transition to="end"/>
                      </bpmCall>
                      <end id="end"/>
                    </bpm>
                    """
                .formatted(id);
            var report = service.preflight("root", ProcessModelType.TBBPM, xml);
            assertThat(report.items())
                .singleElement()
                .satisfies(item -> {
                    assertThat(item.status()).isEqualTo(PreflightItemResponse.ItemStatus.FAIL);
                    assertThat(item.diagnostic().nodeId()).isEqualTo(id);
                    assertThat(item.diagnostic().fieldPath()).isEqualTo("input.source");
                    assertThat(item.diagnostic().problemCode()).isEqualTo("CF_VALIDATION_002");
                    assertThat(item.diagnostic().safeMessage()).contains("visible variables").doesNotContain(
                            "privateVariable");
                    assertThat(item.message()).doesNotContain("privateVariable");
                });
        }
    }

    @Test
    void rejectsInvalidInlineDefinitionBeforeCallingTheEngine() {
        ProcessEngine engine = mock(ProcessEngine.class);
        ProcessDefinitionPreflightService service = new ProcessDefinitionPreflightService(engine);

        assertThatThrownBy(() -> service.preflight("invalid code", ProcessModelType.BPMN, "<definitions/>"))
            .isInstanceOf(ProcessDefinitionPreflightService.InvalidProcessDefinitionException.class)
            .hasMessageContaining("code");
        verifyNoInteractions(engine);
    }

    @Test
    void durablePreparationReportsSafeDiagnosticIdentifiersWithoutCompilerSource() {
        var engine = mock(ProcessEngine.class);
        var tooling = mock(DurableProcessTooling.class);
        var definition = ProcessDefinition.inline(ProcessModelType.TBBPM, "payment.approve", "<bpm/>");
        when(tooling.prepare(definition))
            .thenThrow(DurableProcessException
                .builder(DurableErrorCode.UNSUPPORTED_PROCESS, "Compiler source contains private-literal")
                .context("processCode", "payment.child")
                .context("causeCode", "CF_COMPILE_002")
                .context("problemCode", "invalid\nprivate-literal")
                .build());
        var beans = new StaticListableBeanFactory();
        var durableEngine = mock(DurableProcessEngine.class);
        when(durableEngine.tooling()).thenReturn(tooling);
        beans.addBean("durableEngine", durableEngine);
        var unrelatedTooling = mock(DurableProcessTooling.class);
        beans.addBean("unrelatedTooling", unrelatedTooling);
        var policy = new WorkbenchExecutionProperties(WorkbenchExecutionProperties.Target.DURABLE,
                WorkbenchExecutionProperties.Environment.PRODUCTION, true, false, false, 1, 1, 1, 1);
        var service = new ProcessDefinitionPreflightService(engine, beans.getBeanProvider(DurableProcessEngine.class),
                policy, new DurableRequestLimits(policy));

        var report = service.preflight(definition.code(), definition.modelType(), definition.content());

        assertThat(report.items())
            .singleElement()
            .satisfies(item -> {
                assertThat(item.status()).isEqualTo(PreflightItemResponse.ItemStatus.FAIL);
                assertThat(item.message())
                    .contains("UNSUPPORTED_PROCESS", "payment.child", "CF_COMPILE_002")
                    .doesNotContain("private-literal", "Compiler source");
                assertThat(item.diagnostic().problemCode()).isEqualTo("CF_COMPILE_002");
                assertThat(item.diagnostic().nodeId()).isNull();
            });
        verify(durableEngine).tooling();
        verifyNoInteractions(engine, unrelatedTooling);
    }

    @Test
    void preflightValidatesSemanticsAndChecksTheExactRuntime() {
        ProcessEngine engine = mock(ProcessEngine.class);
        ProcessDefinitionPreflightService service = new ProcessDefinitionPreflightService(engine);

        ProcessTooling tooling = mock(ProcessTooling.class);
        when(engine.tooling()).thenReturn(tooling);
        var localReport = ProcessPreflightReport
            .builder()
            .code("payment.approve")
            .totalDurationMs(7L)
            .addItem(ProcessPreflightReport.ItemType.LINT, ProcessPreflightReport.ItemStatus.PASS, 2L, "private-literal")
            .addItem(ProcessPreflightReport.ItemType.RUNTIME_CHECK, ProcessPreflightReport.ItemStatus.TIMEOUT, 5L,
                    "private-literal")
            .build();
        when(tooling.preflight(any(ProcessDefinition.class), any(ProcessPreflightOptions.class))).thenReturn(
                localReport);
        var report = service.preflight("payment.approve", ProcessModelType.BPMN, "<definitions/>");
        assertThat(report.code()).isEqualTo(localReport.getCode());
        assertThat(report.overallStatus()).isEqualTo(PreflightReportResponse.OverallStatus.FAIL);
        assertThat(report.totalDurationMs()).isEqualTo(7L);
        assertThat(report.items())
            .extracting(PreflightItemResponse::type)
            .containsExactly(PreflightItemResponse.ItemType.LINT, PreflightItemResponse.ItemType.RUNTIME_CHECK);
        assertThat(report.items())
            .extracting(PreflightItemResponse::status)
            .containsExactly(PreflightItemResponse.ItemStatus.PASS, PreflightItemResponse.ItemStatus.TIMEOUT);
        assertThat(report.items()).extracting(PreflightItemResponse::durationMs).containsExactly(2L, 5L);
        assertThat(report.items())
            .extracting(PreflightItemResponse::message)
            .containsExactly("Process LINT stage passed.", "Process RUNTIME_CHECK stage timed out.");

        ArgumentCaptor<ProcessPreflightOptions> optionsCaptor = ArgumentCaptor.forClass(ProcessPreflightOptions.class);
        verify(tooling)
            .preflight(eq(ProcessDefinition.inline(ProcessModelType.BPMN, "payment.approve", "<definitions/>")),
                    optionsCaptor.capture());
        assertThat(optionsCaptor.getValue().isLintEnabled()).isTrue();
        assertThat(optionsCaptor.getValue().isRuntimeCheckEnabled()).isTrue();
    }
}
