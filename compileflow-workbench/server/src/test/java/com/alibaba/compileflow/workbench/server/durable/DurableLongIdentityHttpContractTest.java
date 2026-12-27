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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.alibaba.compileflow.durable.api.DurableOperatorService;
import com.alibaba.compileflow.durable.api.DurableProcessEngine;
import com.alibaba.compileflow.durable.api.command.PauseRunCommand;
import com.alibaba.compileflow.durable.api.command.ResolveEffectCommand;
import com.alibaba.compileflow.durable.api.command.ResolveOutboxEventCommand;
import com.alibaba.compileflow.durable.api.command.ResumeRunCommand;
import com.alibaba.compileflow.durable.api.work.ActiveEffect;
import com.alibaba.compileflow.durable.api.work.ActiveTimer;
import com.alibaba.compileflow.durable.api.work.ActiveWait;
import com.alibaba.compileflow.durable.api.work.ActiveWorkPage;
import com.alibaba.compileflow.durable.api.run.ActiveWorkSummary;
import com.alibaba.compileflow.durable.api.effect.EffectExecutionStatus;
import com.alibaba.compileflow.durable.api.outbox.OutboxEvent;
import com.alibaba.compileflow.durable.api.outbox.OutboxEventPage;
import com.alibaba.compileflow.durable.api.outbox.OutboxEventStatus;
import com.alibaba.compileflow.durable.api.run.ProcessRun;
import com.alibaba.compileflow.durable.api.run.ProcessRunControl;
import com.alibaba.compileflow.durable.api.run.ProcessRunControlState;
import com.alibaba.compileflow.durable.api.run.ProcessRunDefinition;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.api.run.ProcessRunStatus;
import com.alibaba.compileflow.durable.api.timeline.ProcessTimelineCursor;
import com.alibaba.compileflow.durable.api.timeline.ProcessTimelineEvent;
import com.alibaba.compileflow.durable.api.timeline.ProcessTimelineEventCode;
import com.alibaba.compileflow.durable.api.timeline.ProcessTimelinePage;
import com.alibaba.compileflow.durable.runtime.DurableJsonCommands;
import com.alibaba.compileflow.engine.ProcessAliasTarget;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.workbench.server.config.CompileFlowWorkbenchServerProperties;
import com.alibaba.compileflow.workbench.server.config.ServerJacksonConfiguration;
import com.alibaba.compileflow.workbench.server.config.WorkbenchExecutionProperties;
import com.alibaba.compileflow.workbench.server.security.ServerIdentity;
import com.alibaba.compileflow.workbench.server.web.ApiExceptionHandler;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.ByteArrayHttpMessageConverter;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.http.converter.json.ProblemDetailJacksonMixin;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

/**
 * Exercises the real HTTP conversion boundary while leaving persistence behind the native API.
 */
class DurableLongIdentityHttpContractTest {
    private static final Instant NOW = Instant.parse("2026-11-09T00:00:00Z");
    private static final ProcessRunId RUN_ID = new ProcessRunId("123e4567-e89b-42d3-a456-426614174000");
    private static final String EFFECT_ID = "123e4567-e89b-42d3-a456-426614174001";
    private static final String EVENT_ID = "123e4567-e89b-42d3-a456-426614174002";
    private static final String MAX = Long.toString(Long.MAX_VALUE);
    private final DurableProcessEngine engine = mock(DurableProcessEngine.class);
    private final DurableOperatorService operator = mock(DurableOperatorService.class);
    private final DurableJsonCommands commands = mock(DurableJsonCommands.class);
    private ValidatorFactory validation;
    private JsonMapper mapper;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        ProcessRun run = new ProcessRun(RUN_ID, ProcessRef.DEFAULT_NAMESPACE, "approval", null,
                ProcessRunStatus.RUNNABLE, new ProcessRunControl(ProcessRunControlState.ACTIVE, Long.MAX_VALUE),
                ActiveWorkSummary.NONE, NOW, null, null, null, null, NOW, NOW, null);
        OutboxEvent event = new OutboxEvent(RUN_ID, ProcessRef.DEFAULT_NAMESPACE, "approval", null, EVENT_ID,
                "RUN_SUCCEEDED", null, OutboxEventStatus.PENDING, 2, Long.MAX_VALUE, NOW, NOW, null);
        when(engine.operator()).thenReturn(operator);
        when(engine.getRun(RUN_ID)).thenReturn(Optional.of(run));
        when(operator.pauseRun(any())).thenReturn(run);
        when(operator.resumeRun(any())).thenReturn(run);
        when(commands.resolveEffect(any(), any())).thenReturn(run);
        when(operator.getOutboxEvent(RUN_ID, EVENT_ID)).thenReturn(Optional.of(event));
        when(operator.resolveOutboxEvent(any())).thenReturn(event);
        when(operator.listOutboxEvents(any())).thenReturn(new OutboxEventPage(List.of(event), null));
        when(operator.listActiveWork(any()))
            .thenReturn(
                    new ActiveWorkPage(List.of(new ActiveWait("wait-frontier", "approval", null, Long.MAX_VALUE, NOW,
                                            null),
                                    new ActiveTimer("timer-frontier", "delay", Long.MAX_VALUE, NOW, NOW.plusSeconds(1)),
                                    new ActiveEffect(EFFECT_ID, "effect-frontier", "charge",
                                            EffectExecutionStatus.PENDING, Long.MAX_VALUE, 0, 0, null, null, null, null,
                                            null, Long.MAX_VALUE)), null));
        when(operator.listTimeline(any()))
            .thenReturn(
                    new ProcessTimelinePage(RUN_ID, Long.MAX_VALUE,
                            List.of(new ProcessTimelineEvent(Long.MAX_VALUE, ProcessTimelineEventCode.RUN_CREATED, NOW)),
                            new ProcessTimelineCursor("opaque-next-page")));
        when(operator.getRunDefinition(RUN_ID))
            .thenReturn(Optional.of(
                    new ProcessRunDefinition(RUN_ID, ProcessRef.DEFAULT_NAMESPACE, "approval",
                            ProcessRef.version("approval", "v1"), ProcessModelType.TBBPM, "a".repeat(64),
                            "<bpm code='approval'/>",
                            new ProcessRunDefinition.AliasOrigin("production", Long.MAX_VALUE, ProcessAliasTarget.STABLE,
                                    "STABLE_ONLY", null))));
        JsonMapper.Builder builder = JsonMapper.builder();
        new ServerJacksonConfiguration().strictJsonMapperBuilderCustomizer().customize(builder);
        mapper = builder.addMixIn(ProblemDetail.class, ProblemDetailJacksonMixin.class).build();
        validation = Validation.buildDefaultValidatorFactory();
        var policy = new WorkbenchExecutionProperties(WorkbenchExecutionProperties.Target.DURABLE,
                WorkbenchExecutionProperties.Environment.PRODUCTION, true, true, true, 1, 1, 1, 1);
        var identity = mock(ServerIdentity.class);
        when(identity.principal()).thenReturn("trusted-gateway");
        var server = mock(CompileFlowWorkbenchServerProperties.class);
        when(server.getPreviewExecution()).thenReturn(new CompileFlowWorkbenchServerProperties.PreviewExecution(false));
        var controller = new DurableRunController(engine, commands,
                new DurableRequestMetadataReader(mapper, validation.getValidator()), policy,
                new DurableRequestLimits(policy), identity, server);
        mvc = MockMvcBuilders
            .standaloneSetup(controller)
            .setControllerAdvice(new DurableApiExceptionHandler(), new ApiExceptionHandler())
            .setMessageConverters(new ByteArrayHttpMessageConverter(), new JacksonJsonHttpMessageConverter(mapper))
            .build();
        clearInvocations(engine, operator, commands);
    }

    @AfterEach
    void close() {
        validation.close();
    }

    @Test
    void runControlPreservesTheLargestNativeRevision() throws Exception {
        mvc
            .perform(get("/api/durable/runs/" + RUN_ID.value()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.control.revision").isString())
            .andExpect(jsonPath("$.control.revision").value(MAX))
            .andExpect(jsonPath("$.activeWork.waits").value(0));
    }

    @Test
    void activeOccurrencesPreserveSequenceAndAuthorityWithoutStringifyingCounts() throws Exception {
        String actual = mvc
            .perform(get("/api/durable/runs/" + RUN_ID.value() + "/active-work"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].waitOccurrence.occurrenceSequence").isString())
            .andExpect(jsonPath("$.items[0].waitOccurrence.occurrenceSequence").value(MAX))
            .andExpect(jsonPath("$.items[1].timer.occurrenceSequence").isString())
            .andExpect(jsonPath("$.items[1].timer.occurrenceSequence").value(MAX))
            .andExpect(jsonPath("$.items[2].effect.occurrenceSequence").isString())
            .andExpect(jsonPath("$.items[2].effect.occurrenceSequence").value(MAX))
            .andExpect(jsonPath("$.items[2].effect.reviewRevision").isString())
            .andExpect(jsonPath("$.items[2].effect.reviewRevision").value(MAX))
            .andExpect(jsonPath("$.items[2].effect.dispatchAttempts").value(0))
            .andExpect(jsonPath("$.nextCursor").value((Object) null))
            .andReturn()
            .getResponse()
            .getContentAsString();
        Path fixture = Path.of("..", "web", "src", "shared", "contracts", "fixtures", "durable-active-work.json");
        if (Boolean.getBoolean("compileflow.updateContractFixtures")) {
            Files.createDirectories(fixture.getParent());
            Files.writeString(fixture, actual + "\n");
        }
        assertThat(mapper.readTree(actual)).isEqualTo(mapper.readTree(Files.readString(fixture)));
    }

    @Test
    void timelineUsesExactSequencesAndPrimitiveMetadata() throws Exception {
        mvc
            .perform(get("/api/durable/runs/" + RUN_ID.value() + "/timeline"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.runId").value(RUN_ID.value()))
            .andExpect(jsonPath("$.snapshotSequence").isString())
            .andExpect(jsonPath("$.snapshotSequence").value(MAX))
            .andExpect(jsonPath("$.items[0].sequence").isString())
            .andExpect(jsonPath("$.items[0].sequence").value(MAX))
            .andExpect(jsonPath("$.items[0].code").value("RUN_CREATED"))
            .andExpect(jsonPath("$.nextCursor").value("opaque-next-page"));
    }

    @Test
    void definitionRetainsTheExactAdmissionRevisionAndNullablePolicy() throws Exception {
        mvc
            .perform(get("/api/durable/runs/" + RUN_ID.value() + "/definition"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.aliasOrigin.revision").isString())
            .andExpect(jsonPath("$.aliasOrigin.revision").value(MAX))
            .andExpect(jsonPath("$.aliasOrigin.targetingPolicy").value((Object) null));
    }

    @Test
    void outboxUsesAnExactRevisionAndPrimitiveRunIdentity() throws Exception {
        mvc
            .perform(get("/api/durable/outbox"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].runId").value(RUN_ID.value()))
            .andExpect(jsonPath("$.items[0].revision").isString())
            .andExpect(jsonPath("$.items[0].revision").value(MAX))
            .andExpect(jsonPath("$.items[0].attemptCount").value(2))
            .andExpect(jsonPath("$.items[0].processVersion").value((Object) null));
    }

    @Test
    void canonicalZeroAndLargestRevisionReachTheNativeCommandsExactly() throws Exception {
        for (String revision : List.of("0", MAX)) {
            String control = "{\"expectedControlRevision\":\"" + revision + "\",\"reason\":\"verified\"}";
            mvc
                .perform(post("/api/durable/runs/" + RUN_ID.value() + "/pause")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(control))
                .andExpect(status().isOk());
            mvc
                .perform(post("/api/durable/runs/" + RUN_ID.value() + "/resume")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(control))
                .andExpect(status().isOk());
            String effect = "{\"expectedReviewRevision\":\"" + revision
                    + "\",\"decision\":\"CONFIRM_NOT_EXECUTED_RETRY\",\"reason\":\"verified\"}";
            mvc
                .perform(post("/api/durable/runs/" + RUN_ID.value() + "/effects/" + EFFECT_ID + "/resolve")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(effect))
                .andExpect(status().isOk());
            String outbox =
                    "{\"expectedRevision\":\"" + revision + "\",\"decision\":\"ABANDON\",\"reason\":\"verified\"}";
            mvc
                .perform(post("/api/durable/runs/" + RUN_ID.value() + "/outbox/" + EVENT_ID + "/resolve")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(outbox))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.revision").isString())
                .andExpect(jsonPath("$.revision").value(MAX));
        }
        var pause = ArgumentCaptor.forClass(PauseRunCommand.class);
        var resume = ArgumentCaptor.forClass(ResumeRunCommand.class);
        var effect = ArgumentCaptor.forClass(ResolveEffectCommand.class);
        var outbox = ArgumentCaptor.forClass(ResolveOutboxEventCommand.class);
        verify(operator, times(2)).pauseRun(pause.capture());
        verify(operator, times(2)).resumeRun(resume.capture());
        verify(commands, times(2)).resolveEffect(effect.capture(), any());
        verify(operator, times(2)).resolveOutboxEvent(outbox.capture());
        assertThat(pause.getAllValues())
            .extracting(PauseRunCommand::expectedControlRevision)
            .containsExactly(0L, Long.MAX_VALUE);
        assertThat(resume.getAllValues())
            .extracting(ResumeRunCommand::expectedControlRevision)
            .containsExactly(0L, Long.MAX_VALUE);
        assertThat(effect.getAllValues())
            .extracting(ResolveEffectCommand::expectedReviewRevision)
            .containsExactly(0L, Long.MAX_VALUE);
        assertThat(outbox.getAllValues())
            .extracting(ResolveOutboxEventCommand::expectedRevision)
            .containsExactly(0L, Long.MAX_VALUE);
    }

    @Test
    void invalidRevisionTokensRejectBeforeAnyRunLookupOrOperatorCall() throws Exception {
        for (String token :
                List.of("0", "9007199254740993", "null", "\"\"", "\"+1\"", "\"01\"", "\"-0\"", "\"-1\"", "\"1.0\"",
                        "\"1e3\"", "\" 1\"", "\"1 \"", "\"9223372036854775808\"")) {
            String control = "{\"expectedControlRevision\":" + token + ",\"reason\":\"verified\"}";
            for (String operation : List.of("pause", "resume")) {
                mvc
                    .perform(post("/api/durable/runs/" + RUN_ID.value() + "/" + operation)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(control))
                    .andExpect(status().isBadRequest());
            }
            String effect = "{\"expectedReviewRevision\":" + token
                    + ",\"decision\":\"CONFIRM_NOT_EXECUTED_RETRY\",\"reason\":\"verified\"}";
            mvc
                .perform(post("/api/durable/runs/" + RUN_ID.value() + "/effects/" + EFFECT_ID + "/resolve")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(effect))
                .andExpect(status().isBadRequest());
            String outbox = "{\"expectedRevision\":" + token + ",\"decision\":\"ABANDON\",\"reason\":\"verified\"}";
            mvc
                .perform(post("/api/durable/runs/" + RUN_ID.value() + "/outbox/" + EVENT_ID + "/resolve")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(outbox))
                .andExpect(status().isBadRequest());
        }
        verifyNoInteractions(engine, operator, commands);
    }
}
