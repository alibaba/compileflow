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
package com.alibaba.compileflow.workbench.server.durable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import com.alibaba.compileflow.durable.api.DurableOperatorService;
import com.alibaba.compileflow.durable.api.DurableProcessEngine;
import com.alibaba.compileflow.durable.api.outbox.OutboxEventPage;
import com.alibaba.compileflow.durable.api.outbox.OutboxEventQuery;
import com.alibaba.compileflow.durable.api.run.ActiveWorkSummary;
import com.alibaba.compileflow.durable.api.run.ProcessRun;
import com.alibaba.compileflow.durable.api.run.ProcessRunControl;
import com.alibaba.compileflow.durable.api.run.ProcessRunControlState;
import com.alibaba.compileflow.durable.api.run.ProcessRunDefinition;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.api.run.ProcessRunPage;
import com.alibaba.compileflow.durable.api.run.ProcessRunQuery;
import com.alibaba.compileflow.durable.api.run.ProcessRunResult;
import com.alibaba.compileflow.durable.api.run.ProcessRunStatus;
import com.alibaba.compileflow.durable.api.timeline.ProcessTimelinePage;
import com.alibaba.compileflow.durable.api.timeline.ProcessTimelineQuery;
import com.alibaba.compileflow.durable.api.work.ActiveWorkPage;
import com.alibaba.compileflow.durable.api.work.ActiveWorkQuery;
import com.alibaba.compileflow.durable.runtime.DurableJsonCommands;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.workbench.server.api.ApiProblemException;
import com.alibaba.compileflow.workbench.server.config.CompileFlowWorkbenchServerProperties;
import com.alibaba.compileflow.workbench.server.config.WorkbenchExecutionProperties;
import com.alibaba.compileflow.workbench.server.security.ServerIdentity;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DurableRunControllerTest {
    @Test
    void independentPermissionGatesRejectBeforeTouchingTheEngine() {
        var engine = mock(DurableProcessEngine.class);
        var operator = mock(DurableOperatorService.class);
        when(engine.operator()).thenReturn(operator);
        var commands = mock(DurableJsonCommands.class);
        var metadata = mock(DurableRequestMetadataReader.class);
        var policy = new WorkbenchExecutionProperties(WorkbenchExecutionProperties.Target.DURABLE,
                WorkbenchExecutionProperties.Environment.PRODUCTION, false, false, false, 1, 1, 1, 1);
        var server = mock(CompileFlowWorkbenchServerProperties.class);
        when(server.getPreviewExecution()).thenReturn(new CompileFlowWorkbenchServerProperties.PreviewExecution(true));
        var identity = mock(ServerIdentity.class);
        when(identity.principal()).thenReturn("trusted-gateway");
        var controller = new DurableRunController(engine, commands, metadata, policy, new DurableRequestLimits(policy),
                identity, server);
        String id = UUID.randomUUID().toString();
        assertThatThrownBy(() -> controller.result(id)).isInstanceOf(ApiProblemException.class);
        assertThatThrownBy(() -> controller.cancel(id)).isInstanceOf(ApiProblemException.class);
        assertThatThrownBy(() -> controller.start(new byte[0])).isInstanceOf(ApiProblemException.class);
        assertThatThrownBy(() -> controller.preview(new byte[0])).isInstanceOf(ApiProblemException.class);
        assertThatThrownBy(() -> controller.resolveEffect(id, UUID.randomUUID().toString(), new byte[0]))
            .isInstanceOf(ApiProblemException.class);
        verify(engine).operator();
        verifyNoMoreInteractions(engine);
        verifyNoInteractions(operator, commands, metadata);
    }

    @Test
    void allReadEndpointsUseOnlyQueryContractsEvenWhenCommandsAreEnabled() {
        var engine = mock(DurableProcessEngine.class);
        var operator = mock(DurableOperatorService.class);
        when(engine.operator()).thenReturn(operator);
        var commands = mock(DurableJsonCommands.class);
        var metadata = mock(DurableRequestMetadataReader.class);
        ProcessRunId id = ProcessRunId.random();
        Instant now = Instant.parse("2026-10-18T00:00:00Z");
        var run = new ProcessRun(id, ProcessRef.DEFAULT_NAMESPACE, "approval", null, ProcessRunStatus.RUNNABLE,
                new ProcessRunControl(ProcessRunControlState.ACTIVE, 0), ActiveWorkSummary.NONE, now, null, null, null,
                null, now, now, null);
        var definition = new ProcessRunDefinition(id, ProcessRef.DEFAULT_NAMESPACE, "approval", null,
                ProcessModelType.TBBPM, "a".repeat(64), "<bpm code='approval'/>", null);
        var runQuery = new ProcessRunQuery(ProcessRef.DEFAULT_NAMESPACE, "approval", Set.of(), null, 20);
        var timelineQuery = ProcessTimelineQuery.firstPage(id, 50);
        var workQuery = ActiveWorkQuery.firstPage(id, 50);
        var outboxQuery = new OutboxEventQuery(ProcessRef.DEFAULT_NAMESPACE, "approval", Set.of(), null, 20);
        when(engine.getRun(id)).thenReturn(Optional.of(run));
        when(engine.listRuns(runQuery)).thenReturn(new ProcessRunPage(List.of(run), null));
        when(engine.getRunResult(id))
            .thenReturn(
                    new ProcessRunResult.NotCompleted(id, ProcessRef.DEFAULT_NAMESPACE, "approval", null,
                            ProcessRunStatus.RUNNABLE));
        when(operator.getRunDefinition(id)).thenReturn(Optional.of(definition));
        when(operator.listTimeline(timelineQuery)).thenReturn(new ProcessTimelinePage(id, 1, List.of(), null));
        when(operator.listActiveWork(workQuery)).thenReturn(new ActiveWorkPage(List.of(), null));
        when(operator.listOutboxEvents(outboxQuery)).thenReturn(new OutboxEventPage(List.of(), null));
        var policy = new WorkbenchExecutionProperties(WorkbenchExecutionProperties.Target.DURABLE,
                WorkbenchExecutionProperties.Environment.PRODUCTION, true, true, true, 1, 1, 1, 1);
        var server = mock(CompileFlowWorkbenchServerProperties.class);
        when(server.getPreviewExecution()).thenReturn(new CompileFlowWorkbenchServerProperties.PreviewExecution(false));
        var identity = mock(ServerIdentity.class);
        when(identity.principal()).thenReturn("trusted-gateway");
        var controller = new DurableRunController(engine, commands, metadata, policy, new DurableRequestLimits(policy),
                identity, server);

        assertThat(controller.list("approval", Set.of(), null, 20).items()).hasSize(1);
        assertThat(controller.get(id.value())).isEqualTo(DurableRunResponse.from(run));
        assertThat(controller.definition(id.value())).isEqualTo(DurableRunDefinitionResponse.from(definition));
        assertThat(controller.result(id.value())).isNotNull();
        assertThat(controller.timeline(id.value(), null, 50)).isNotNull();
        assertThat(controller.activeWork(id.value(), null, 50).items()).isEmpty();
        assertThat(controller.outbox("approval", Set.of(), null, 20).items()).isEmpty();

        verify(engine).operator();
        verify(engine).listRuns(runQuery);
        verify(engine, times(5)).getRun(id);
        verify(engine).getRunResult(id);
        verify(operator).getRunDefinition(id);
        verify(operator).listTimeline(timelineQuery);
        verify(operator).listActiveWork(workQuery);
        verify(operator).listOutboxEvents(outboxQuery);
        verifyNoMoreInteractions(engine, operator);
        verifyNoInteractions(commands, metadata);
    }

    @Test
    void definitionUsesTheOperatorViewOwnedByTheInjectedRoot() {
        var engine = mock(DurableProcessEngine.class);
        var operator = mock(DurableOperatorService.class);
        when(engine.operator()).thenReturn(operator);
        ProcessRunId id = ProcessRunId.random();
        Instant now = Instant.parse("2026-10-18T00:00:00Z");
        var run = new ProcessRun(id, ProcessRef.DEFAULT_NAMESPACE, "approval", null, ProcessRunStatus.RUNNABLE,
                new ProcessRunControl(ProcessRunControlState.ACTIVE, 0), ActiveWorkSummary.NONE, now, null, null, null,
                null, now, now, null);
        var definition = new ProcessRunDefinition(id, ProcessRef.DEFAULT_NAMESPACE, "approval", null,
                ProcessModelType.TBBPM, "a".repeat(64), "<bpm code='approval'/>", null);
        when(engine.getRun(id)).thenReturn(Optional.of(run));
        when(operator.getRunDefinition(id)).thenReturn(Optional.of(definition));
        var policy = WorkbenchExecutionProperties.defaults();
        var server = mock(CompileFlowWorkbenchServerProperties.class);
        when(server.getPreviewExecution()).thenReturn(new CompileFlowWorkbenchServerProperties.PreviewExecution(false));
        var identity = mock(ServerIdentity.class);
        when(identity.principal()).thenReturn("trusted-gateway");
        var controller = new DurableRunController(engine, mock(DurableJsonCommands.class),
                mock(DurableRequestMetadataReader.class), policy, new DurableRequestLimits(policy), identity, server);

        assertThat(controller.definition(id.value())).isEqualTo(DurableRunDefinitionResponse.from(definition));
        verify(engine).operator();
        verify(engine).getRun(id);
        verify(operator).getRunDefinition(id);
        verifyNoMoreInteractions(engine, operator);
    }
}
