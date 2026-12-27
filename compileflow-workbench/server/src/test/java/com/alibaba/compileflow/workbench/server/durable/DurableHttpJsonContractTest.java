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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.alibaba.compileflow.durable.api.DurableProcessEngine;
import com.alibaba.compileflow.durable.api.command.EffectResolutionDecision;
import com.alibaba.compileflow.durable.api.command.ResolveEffectCommand;
import com.alibaba.compileflow.durable.api.error.DurableErrorCode;
import com.alibaba.compileflow.durable.api.error.DurableProcessException;
import com.alibaba.compileflow.durable.api.run.ActiveWorkSummary;
import com.alibaba.compileflow.durable.api.audit.AuditPrincipal;
import com.alibaba.compileflow.durable.api.outbox.OutboxEvent;
import com.alibaba.compileflow.durable.api.outbox.OutboxEventStatus;
import com.alibaba.compileflow.durable.api.run.ProcessRun;
import com.alibaba.compileflow.durable.api.run.ProcessRunControl;
import com.alibaba.compileflow.durable.api.run.ProcessRunControlState;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.api.run.ProcessRunStatus;
import com.alibaba.compileflow.durable.api.validation.DurableScheduleTime;
import com.alibaba.compileflow.durable.runtime.DurableProcessEngineConfig;
import com.alibaba.compileflow.durable.runtime.DurableProcessEngineFactory;
import com.alibaba.compileflow.durable.runtime.codec.RunContinuationCodec;
import com.alibaba.compileflow.durable.runtime.DurableJsonCommands;
import com.alibaba.compileflow.durable.runtime.process.DurableProcessIdentity;
import com.alibaba.compileflow.durable.runtime.process.DurableProcessRuntimeManager;
import com.alibaba.compileflow.durable.runtime.process.InMemoryDurableProcessRuntimeCache;
import com.alibaba.compileflow.durable.runtime.program.DurableInterpretedProgramCompiler;
import com.alibaba.compileflow.durable.spi.admission.DurableVersionDefinitionSource;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessDefinitionDigest;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.config.ProcessDefinitionConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.workbench.server.config.CompileFlowWorkbenchServerProperties;
import com.alibaba.compileflow.workbench.server.config.ServerJacksonConfiguration;
import com.alibaba.compileflow.workbench.server.config.WorkbenchExecutionProperties;
import com.alibaba.compileflow.workbench.server.security.ServerIdentity;
import com.alibaba.compileflow.workbench.server.web.ApiExceptionHandler;
import com.alibaba.compileflow.workbench.server.web.RequestBodySizeFilter;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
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
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.util.unit.DataSize;
import tools.jackson.databind.json.JsonMapper;

/**
 * Real HTTP conversion and JSON admission; only the persistence authority is a test double.
 */
class DurableHttpJsonContractTest {
    private static final Instant NOW = Instant.parse("2026-10-15T00:00:00Z");
    private static final String DEFINITION =
            """
            <bpm code="numbers">
              <var name="value" dataType="java.lang.Double" inOutType="param"/>
              <var name="amount" dataType="java.math.BigDecimal" inOutType="param"/>
              <var name="id" dataType="java.lang.Long" inOutType="param"/>
              <start id="start"><transition to="end"/></start><end id="end"/>
            </bpm>
            """;
    private final DurableStore store = mock(DurableStore.class);
    private final Map<UUID, DurableStore.StoredProcess> definitions = new HashMap<>();
    private final Map<ProcessRunId, ProcessRun> runs = new HashMap<>();
    private DurableStore.NewRun submitted;
    private ValidatorFactory validation;
    private DurableProcessEngine engine;
    private JsonMapper mapper;
    private DurableRequestMetadataReader metadata;
    private DurableRequestLimits limits;
    private CompileFlowWorkbenchServerProperties server;
    private WorkbenchExecutionProperties policy;
    private ServerIdentity identity;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        when(store.registerProcess(any())).thenAnswer(call -> {
            DurableStore.ProcessRegistration registration = call.getArgument(0);
            return definitions.computeIfAbsent(registration.processId(), id -> new DurableStore.StoredProcess(id,
                    registration.processCode(), registration.modelType(), registration.definitionBytes(),
                    registration.definitionDigest(), NOW));
        });
        when(store.findProcess(any())).thenAnswer(call -> Optional.ofNullable(definitions.get(call.getArgument(0))));
        when(store.findRun(any())).thenAnswer(call -> Optional.ofNullable(runs.get(call.getArgument(0))));
        when(store.start(any())).thenAnswer(call -> {
            submitted = call.getArgument(0);
            DurableStore.RunProcess process = submitted.rootProcess();
            ProcessRun view = new ProcessRun(submitted.runId(), process.namespace(), process.processCode(),
                    process.processVersion(), ProcessRunStatus.RUNNABLE,
                    new ProcessRunControl(ProcessRunControlState.ACTIVE, 0), ActiveWorkSummary.NONE, NOW, null, null,
                    null, null, NOW, NOW, null);
            runs.put(view.runId(), view);
            return view;
        });
        engine = DurableProcessEngineFactory.create(DurableProcessEngineConfig
            .builder(store)
            .runtimeMode(ProcessRuntimeMode.INTERPRETED)
            .versionDefinitionSource(version -> Optional.of(
                    new DurableVersionDefinitionSource.VersionDefinition(ProcessDefinition.inline(ProcessModelType.TBBPM,
                            "numbers", DEFINITION))))
            .worker(
                    new DurableProcessEngineConfig.Worker(false, null, Duration.ofSeconds(30), Duration.ofMillis(100),
                            Duration.ofSeconds(1), 100, 4, 1, 1, 1))
            .build());
        JsonMapper.Builder builder = JsonMapper.builder();
        new ServerJacksonConfiguration().strictJsonMapperBuilderCustomizer().customize(builder);
        mapper = builder.addMixIn(ProblemDetail.class, ProblemDetailJacksonMixin.class).build();
        validation = Validation.buildDefaultValidatorFactory();
        metadata = new DurableRequestMetadataReader(mapper, validation.getValidator());
        policy = new WorkbenchExecutionProperties(WorkbenchExecutionProperties.Target.DURABLE,
                WorkbenchExecutionProperties.Environment.PREVIEW, true, true, true, 1, 1, 1, 1);
        limits = new DurableRequestLimits(policy);
        server = mock(CompileFlowWorkbenchServerProperties.class);
        when(server.getPreviewExecution()).thenReturn(new CompileFlowWorkbenchServerProperties.PreviewExecution(true));
        when(server.getHttp()).thenReturn(new CompileFlowWorkbenchServerProperties.Http(DataSize.ofKilobytes(16)));
        identity = mock(ServerIdentity.class);
        when(identity.principal()).thenReturn("trusted-http-operator");
        mvc = http(DurableProcessEngineFactory.createJsonCommands(engine));
    }

    @AfterEach
    void close() {
        if (engine != null) {
            engine.close();
        }
        if (validation != null) {
            validation.close();
        }
    }

    @Test
    void timelineHttpJsonMatchesTheFrontendContractFixture() throws Exception {
        String id = "123e4567-e89b-42d3-a456-426614174000";
        String body =
                "{\"runId\":\"" + id + "\",\"processCode\":\"numbers\",\"routing\":{\"version\":\"v1\"},\"params\":{}}";
        mvc
            .perform(post("/api/durable/runs").contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isAccepted());
        when(store.listTimeline(any()))
            .thenReturn(
                    new DurableStore.TimelinePage(1, List.of(new DurableStore.JournalFact(1, "RUN_CREATED", null, NOW)),
                            null));
        String actual = mvc
            .perform(MockMvcRequestBuilders.get("/api/durable/runs/" + id + "/timeline"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
        Path fixture = Path.of("..", "web", "src", "shared", "contracts", "fixtures", "durable-timeline.json");
        if (Boolean.getBoolean("compileflow.updateContractFixtures")) {
            Files.createDirectories(fixture.getParent());
            Files.writeString(fixture, actual + "\n");
        }
        assertThat(mapper.readTree(actual)).isEqualTo(mapper.readTree(Files.readString(fixture)));
    }

    @Test
    void rawVersionAdmissionPreservesDeclaredNumericValues() throws Exception {
        for (String negativeZero : new String[] {"-0", "-0.0", "-0.00", "-0E0"}) {
            mvc
                .perform(post("/api/durable/runs")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(startBody("{\"value\":" + negativeZero + ",\"amount\":1.00,\"id\":9007199254740993}")))
                .andExpect(status().isAccepted());
            assertNumbers();
        }
    }

    @Test
    void rawPreviewAdmissionPreservesDeclaredNumericValues() throws Exception {
        String body = "{\"runId\":\"" + ProcessRunId.random().value()
                + "\",\"code\":\"numbers\",\"modelType\":\"TBBPM\",\"xml\":" + mapper.writeValueAsString(DEFINITION)
                + ",\"params\":{\"value\":-0.0,\"amount\":1.00,\"id\":9007199254740993}}";
        mvc
            .perform(post("/api/durable/preview-runs").contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isAccepted());
        assertNumbers();
    }

    @Test
    void invalidPreviewSchedulesExposePortableBoundsBeforeRunAdmission() throws Exception {
        for (String schedule :
                List.of("<waitTask id=\"boundary\" deadlineAt=\"" + DurableScheduleTime.MINIMUM.minusMillis(1)
                        + "\"><transition to=\"end\"/></waitTask>",
                        "<waitTask id=\"boundary\" deadlineAt=\"" + DurableScheduleTime.MAXIMUM.plusMillis(1)
                        + "\"><transition to=\"end\"/></waitTask>",
                        "<waitTask id=\"boundary\" timeout=\"" + DurableScheduleTime.MAX_DELAY.plusMillis(1)
                        + "\"><transition to=\"end\"/></waitTask>",
                        "<timerTask id=\"boundary\" duration=\"" + DurableScheduleTime.MAX_DELAY.plusMillis(1)
                        + "\"><transition to=\"end\"/></timerTask>",
                        "<timerTask id=\"boundary\" wakeAt=\"" + DurableScheduleTime.MAXIMUM.plusMillis(1)
                        + "\"><transition to=\"end\"/></timerTask>")) {
            String xml = "<bpm code=\"numbers\"><start id=\"start\"><transition to=\"boundary\"/></start>" + schedule
                    + "<end id=\"end\"/></bpm>";
            var response = mvc
                .perform(post("/api/durable/preview-runs")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(previewBody(xml)))
                .andExpect(status().is(422))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("DURABLE_UNSUPPORTED_PROCESS"))
                .andReturn()
                .getResponse();
            assertThat(mapper.readTree(response.getContentAsString(StandardCharsets.UTF_8)).get("detail").asString())
                .as("Invalid schedule: %s", schedule)
                .contains(DurableScheduleTime.MINIMUM.toString(), DurableScheduleTime.MAXIMUM.toString(),
                        DurableScheduleTime.MAX_DELAY.toString(), "whole-millisecond");
        }
        verify(store, never()).start(any());
    }

    @Test
    void submillisecondWaitFailsSharedSyntaxChecksBeforeDurableAdmission() throws Exception {
        String xml =
                "<bpm code=\"numbers\"><start id=\"start\"><transition to=\"boundary\"/></start>"
                + "<waitTask id=\"boundary\" timeout=\"PT0.0001S\"><transition to=\"end\"/></waitTask><end id=\"end\"/></bpm>";
        mvc
            .perform(post("/api/durable/preview-runs")
                .contentType(MediaType.APPLICATION_JSON)
                .content(previewBody(xml)))
            .andExpect(status().is(422))
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(jsonPath("$.code").value("DURABLE_UNSUPPORTED_PROCESS"))
            .andExpect(jsonPath("$.detail")
                .value(
                        "The operation failed with UNSUPPORTED_PROCESS."
                        + " After an ambiguous start response, query the same Run ID before taking further action."));
        verify(store, never()).start(any());
    }

    @Test
    void typedSchedulingProblemDisclosesOnlyFixedSafeGuidance() throws Exception {
        DurableJsonCommands commands = mock(DurableJsonCommands.class);
        when(commands.start(any(ProcessRunId.class), any(ProcessDefinition.class), any(byte[].class)))
            .thenThrow(schedulingDiagnosticFailure(DurableErrorCode.UNSUPPORTED_PROCESS, "DURABLE_TIME_INVALID"));

        var response = http(commands)
            .perform(post("/api/durable/preview-runs")
                .contentType(MediaType.APPLICATION_JSON)
                .content(previewBody(DEFINITION)))
            .andExpect(status().is(422))
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(jsonPath("$.code").value("DURABLE_UNSUPPORTED_PROCESS"))
            .andReturn()
            .getResponse();
        String body = response.getContentAsString(StandardCharsets.UTF_8);
        assertThat(mapper.readTree(body).get("detail").asString())
            .contains(DurableScheduleTime.MINIMUM.toString(), DurableScheduleTime.MAXIMUM.toString(),
                    DurableScheduleTime.MAX_DELAY.toString(), "whole-millisecond");
        assertThat(body).doesNotContain("secret-", "IllegalStateException", "nodeId", "privateContext");
        verifyNoInteractions(store);
    }

    @Test
    void otherDurableProblemsKeepTheirGenericRedactedGuidance() throws Exception {
        for (DurableProcessException failure :
                List.of(schedulingDiagnosticFailure(DurableErrorCode.UNSUPPORTED_PROCESS, "secret-problem"),
                        schedulingDiagnosticFailure(DurableErrorCode.UNSUPPORTED_PROCESS, null),
                        schedulingDiagnosticFailure(DurableErrorCode.INVALID_ARGUMENT, "DURABLE_TIME_INVALID"))) {
            DurableJsonCommands commands = mock(DurableJsonCommands.class);
            when(commands.start(any(ProcessRunId.class), any(ProcessDefinition.class), any(byte[].class))).thenThrow(
                    failure);

            var response = http(commands)
                .perform(post("/api/durable/preview-runs")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(previewBody(DEFINITION)))
                .andExpect(status().is(failure.getErrorCode() == DurableErrorCode.INVALID_ARGUMENT ? 400 : 422))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("DURABLE_" + failure.getErrorCode().name()))
                .andExpect(jsonPath("$.detail")
                    .value(
                            "The operation failed with " + failure.getErrorCode().name()
                            + ". After an ambiguous start response, query the same Run ID before taking further action."))
                .andReturn()
                .getResponse();
            assertThat(response.getContentAsString(StandardCharsets.UTF_8))
                .doesNotContain("secret-", "IllegalStateException", "nodeId", "privateContext",
                        DurableScheduleTime.MINIMUM.toString(), DurableScheduleTime.MAXIMUM.toString());
        }
        verifyNoInteractions(store);
    }

    @Test
    void invalidNumbersNeverSubmitARun() throws Exception {
        for (String params :
                new String[] {"{\"value\":1e400}", "{\"value\":\"NaN\"}", "{\"id\":9223372036854775808}",
                "{\"id\":1.1}",
                "{\"value\":true}", "{\"undeclared\":1}"}) {
            mvc
                .perform(post("/api/durable/runs").contentType(MediaType.APPLICATION_JSON).content(startBody(params)))
                .andExpect(status().isBadRequest());
        }
        verify(store, never()).start(any());
    }

    @Test
    void strictMetadataAndJsonShapeRejectBeforeAdmission() throws Exception {
        String valid = startBody("{}");
        String[] malformed = {"[]", valid + " {}", valid.substring(0, valid.length() - 1),
                valid.replace("\"params\":{}", "\"params\":[]"),
                valid.replace("\"params\":{}", "\"params\":{},\"params\":{}"),
                valid.replace("\"params\":{}", "\"params\":{\"value\":1,\"value\":2}"),
                valid.replace("\"params\":{}", "\"params\":{\"nested\":{\"a\":1,\"a\":2}}"),
                valid.replace("\"params\":{}", "\"params\":{},\"unexpected\":true"),
                valid.replace("\"version\":\"v1\"", "\"version\":\"v1\",\"unexpected\":true"),
                valid.replace("\"processCode\":\"numbers\"", "\"processCode\":12")};
        for (String body : malformed) {
            mvc
                .perform(post("/api/durable/runs").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST_BODY"));
        }
        mvc
            .perform(post("/api/durable/runs")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"runId\":\"\",\"processCode\":\"numbers\",\"routing\":null}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        verifyNoInteractions(store);
    }

    @Test
    void invalidAliasRoutingValuesHaveTheSameProblemCodeAsImmediateExecution() throws Exception {
        for (Map<String, Object> routing :
                List.<Map<String, Object>>of(Map.of("alias", "production", "routingKey", "private-route".repeat(50)),
                        Map.of("alias", "production", "attributes", Map.of("__cf_private-attribute", "private-value")),
                        Map.of("alias", "production", "attributes",
                                java.util.Collections.singletonMap("private-attribute", null)),
                        Map.of("alias", "production" + Character.toString(0)))) {
            String body = mapper.writeValueAsString(Map.of("runId", ProcessRunId.random().value(), "processCode",
                    "numbers", "routing", routing, "params", Map.of()));
            String response = mvc
                .perform(post("/api/durable/runs").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andReturn()
                .getResponse()
                .getContentAsString();
            assertThat(response).doesNotContain("private-route", "private-attribute", "private-value");
        }
        verifyNoInteractions(store);
    }

    @Test
    void effectResolutionForwardsOriginalResultAndTrustedAuditMetadata() throws Exception {
        mvc
            .perform(post("/api/durable/runs").contentType(MediaType.APPLICATION_JSON).content(startBody("{}")))
            .andExpect(status().isAccepted());
        ProcessRun run = runs.get(submitted.runId());
        DurableJsonCommands commands = mock(DurableJsonCommands.class);
        when(commands.resolveEffect(any(), any())).thenReturn(run);
        String effectId = UUID.randomUUID().toString();
        byte[] body = ("{\"expectedReviewRevision\":\"7\",\"decision\":\"CONFIRM_SUCCEEDED\",\"reason\":"
                + "\"verified\",\"auditContextId\":\"review-1\",\"result\":{\"value\":-0.00,\"amount\":1.00}" + "}")
            .getBytes(StandardCharsets.UTF_8);
        http(commands)
            .perform(post("/api/durable/runs/{runId}/effects/{effectId}/resolve", run.runId().value(), effectId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(status().isOk());
        ArgumentCaptor<ResolveEffectCommand> command = ArgumentCaptor.forClass(ResolveEffectCommand.class);
        ArgumentCaptor<byte[]> bytes = ArgumentCaptor.forClass(byte[].class);
        verify(commands).resolveEffect(command.capture(), bytes.capture());
        assertThat(bytes.getValue()).containsExactly(body);
        assertThat(command.getValue())
            .isEqualTo(
                    new ResolveEffectCommand(run.runId(), effectId, 7, EffectResolutionDecision.CONFIRM_SUCCEEDED,
                            Map.of(), new AuditPrincipal("trusted-http-operator"), "verified", "review-1"));
    }

    @Test
    void zeroRevisionResolutionsReachTheStoreThroughThePublicOperatorBoundary() throws Exception {
        mvc
            .perform(post("/api/durable/runs").contentType(MediaType.APPLICATION_JSON).content(startBody("{}")))
            .andExpect(status().isAccepted());
        ProcessRun run = runs.get(submitted.runId());
        String effectId = UUID.randomUUID().toString();
        when(store.resolveEffect(any())).thenReturn(run);
        mvc
            .perform(post("/api/durable/runs/{runId}/effects/{effectId}/resolve", run.runId().value(), effectId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                        """
                        {"expectedReviewRevision":"0","decision":"CONFIRM_NOT_EXECUTED_RETRY","reason":"verified"}
                        """))
            .andExpect(status().isOk());
        ArgumentCaptor<DurableStore.EffectResolution> effect =
                ArgumentCaptor.forClass(DurableStore.EffectResolution.class);
        verify(store).resolveEffect(effect.capture());
        assertThat(effect.getValue().expectedReviewRevision()).isZero();
        assertThat(effect.getValue().actor()).isEqualTo(new AuditPrincipal("trusted-http-operator"));

        String eventId = UUID.randomUUID().toString();
        OutboxEvent event = new OutboxEvent(run.runId(), run.namespace(), run.processCode(), run.processVersion(),
                eventId, "RUN_SUCCEEDED", null, OutboxEventStatus.PENDING, 0, 0, NOW, NOW, null);
        when(store.findOutbox(run.runId(), UUID.fromString(eventId))).thenReturn(Optional.of(event));
        when(store.resolveOutbox(any()))
            .thenReturn(
                    new OutboxEvent(run.runId(), run.namespace(), run.processCode(), run.processVersion(), eventId,
                            "RUN_SUCCEEDED", null, OutboxEventStatus.ABANDONED, 0, 1, NOW, NOW, NOW));
        mvc
            .perform(post("/api/durable/runs/{runId}/outbox/{eventId}/resolve", run.runId().value(), eventId)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"expectedRevision":"0","decision":"ABANDON","reason":"verified"}
                        """))
            .andExpect(status().isOk());
        ArgumentCaptor<DurableStore.OutboxResolution> outbox =
                ArgumentCaptor.forClass(DurableStore.OutboxResolution.class);
        verify(store).resolveOutbox(outbox.capture());
        assertThat(outbox.getValue().expectedRevision()).isZero();
        assertThat(outbox.getValue().actor()).isEqualTo(new AuditPrincipal("trusted-http-operator"));
    }

    @Test
    void bodyLimitAndJsonMediaTypeRemainEnforced() throws Exception {
        mvc
            .perform(post("/api/durable/runs").contentType(MediaType.TEXT_PLAIN).content(startBody("{}")))
            .andExpect(status().isUnsupportedMediaType());
        mvc
            .perform(post("/api/durable/runs").contentType(MediaType.APPLICATION_JSON).content(" ".repeat(17 * 1024)))
            .andExpect(status().isContentTooLarge())
            .andExpect(jsonPath("$.code").value("PAYLOAD_TOO_LARGE"));
        verifyNoInteractions(store);
    }

    @Test
    void admissionBudgetRejectsBeforeJsonAdmission() {
        limits.admit(() -> {
            try {
                mvc
                    .perform(post("/api/durable/runs")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(startBody("{}")))
                    .andExpect(status().isTooManyRequests());
            } catch (Exception failure) {
                throw new AssertionError(failure);
            }
            return null;
        });
        verifyNoInteractions(store);
    }

    @Test
    void metadataReaderDoesNotMaterializeBusinessValues() {
        // An exponent outside BigDecimal scale is valid JSON and irrelevant to routing metadata.
        // The selected business type, not the global untyped Map mapper, owns its eventual rejection.
        DurableRequests.Start request =
                metadata.start(startBody("{\"value\":1e9999999999}").getBytes(StandardCharsets.UTF_8));
        assertThat(request.processCode()).isEqualTo("numbers");
        assertThat(request.params()).isNull();
    }

    @Test
    void storedDefinitionMaterializationFailureIsAnInternalProblem() throws Exception {
        ProcessRunId id = startDefinitionRun();
        DurableStore.StoredProcess source = definitions.get(submitted.rootProcess().processId());
        when(store.findRunDefinition(id))
            .thenAnswer(call -> {
                // The provider materializes persisted columns through the actual validating record.
                new DurableStore.StoredProcess(source.processId(), source.processCode(), source.modelType(),
                        source.definitionBytes(), "0".repeat(64), NOW);
                throw new AssertionError("A corrupt persisted digest must not materialize");
            });

        var response = mvc
            .perform(get("/api/durable/runs/" + id.value() + "/definition"))
            .andExpect(status().isInternalServerError())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(jsonPath("$.code").value("DURABLE_INTERNAL_ERROR"))
            .andReturn()
            .getResponse();
        assertThat(response.getContentAsString(StandardCharsets.UTF_8))
            .doesNotContain("definitionDigest does not match", "IllegalArgumentException");
    }

    @Test
    void storedDefinitionWithInvalidUtf8IsAnInternalProblem() throws Exception {
        ProcessRunId id = startDefinitionRun();
        byte[] invalidUtf8 = {(byte) 0xc3, 0x28};
        String digest = ProcessDefinitionDigest.compute(ProcessModelType.TBBPM, "numbers", invalidUtf8);
        UUID processId = DurableProcessIdentity.fromDefinitionDigest(digest);
        var source =
                new DurableStore.StoredProcess(processId, "numbers", ProcessModelType.TBBPM, invalidUtf8, digest, NOW);
        var root = new DurableStore.RunProcess(processId, submitted.rootProcess().namespace(), "numbers",
                submitted.rootProcess().processVersion());
        when(store.findRunDefinition(id)).thenReturn(Optional.of(new DurableStore.RunDefinition(id, root, source, null)));

        var response = mvc
            .perform(get("/api/durable/runs/" + id.value() + "/definition"))
            .andExpect(status().isInternalServerError())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(jsonPath("$.code").value("DURABLE_INTERNAL_ERROR"))
            .andReturn()
            .getResponse();
        assertThat(response.getContentAsString(StandardCharsets.UTF_8))
            .doesNotContain("Stored Run definition", "MalformedInputException", "IllegalArgumentException");
    }

    @Test
    void storedDefinitionIdentityMismatchRetainsItsExplicitDomainError() throws Exception {
        ProcessRunId id = startDefinitionRun();
        DurableStore.StoredProcess admitted = definitions.get(submitted.rootProcess().processId());
        UUID inconsistentId = new UUID(0, 1);
        var source = new DurableStore.StoredProcess(inconsistentId, admitted.processCode(), admitted.modelType(),
                admitted.definitionBytes(), admitted.definitionDigest(), NOW);
        var root = new DurableStore.RunProcess(inconsistentId, submitted.rootProcess().namespace(), "numbers",
                submitted.rootProcess().processVersion());
        when(store.findRunDefinition(id)).thenReturn(Optional.of(new DurableStore.RunDefinition(id, root, source, null)));

        mvc
            .perform(get("/api/durable/runs/" + id.value() + "/definition"))
            .andExpect(status().is(422))
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(jsonPath("$.code").value("DURABLE_ARTIFACT_DIGEST_MISMATCH"));
    }

    @Test
    void storedDefinitionSuccessAndAbsenceRetainTheirTransportContracts() throws Exception {
        ProcessRunId id = startDefinitionRun();
        DurableStore.StoredProcess source = definitions.get(submitted.rootProcess().processId());
        when(store.findRunDefinition(id))
            .thenReturn(Optional.of(new DurableStore.RunDefinition(id, submitted.rootProcess(), source, null)));

        mvc
            .perform(get("/api/durable/runs/" + id.value() + "/definition"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.runId").value(id.value()))
            .andExpect(jsonPath("$.xml").value(DEFINITION))
            .andExpect(jsonPath("$.definitionDigest").value(source.definitionDigest()));

        when(store.findRunDefinition(id)).thenReturn(Optional.empty());
        mvc
            .perform(get("/api/durable/runs/" + id.value() + "/definition"))
            .andExpect(status().isNotFound())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
    }

    private ProcessRunId startDefinitionRun() throws Exception {
        mvc
            .perform(post("/api/durable/runs").contentType(MediaType.APPLICATION_JSON).content(startBody("{}")))
            .andExpect(status().isAccepted());
        return submitted.runId();
    }

    private MockMvc http(DurableJsonCommands commands) {
        DurableRunController controller =
                new DurableRunController(engine, commands, metadata, policy, limits, identity, server);
        return MockMvcBuilders
            .standaloneSetup(controller)
            .setControllerAdvice(new DurableApiExceptionHandler(), new ApiExceptionHandler())
            .setMessageConverters(new ByteArrayHttpMessageConverter(), new JacksonJsonHttpMessageConverter(mapper))
            .addFilters(new RequestBodySizeFilter(server, mapper))
            .build();
    }

    private String previewBody(String xml) throws Exception {
        return "{\"runId\":\"" + ProcessRunId.random().value()
                + "\",\"code\":\"numbers\",\"modelType\":\"TBBPM\",\"xml\":" + mapper.writeValueAsString(xml)
                + ",\"params\":{}}";
    }

    private static DurableProcessException schedulingDiagnosticFailure(DurableErrorCode code, String problemCode) {
        var failure = DurableProcessException
            .builder(code, "secret-message", new IllegalStateException("secret-cause"))
            .context("nodeId", "secret-node")
            .context("privateContext", "secret-context");
        if (problemCode != null) {
            failure.context("problemCode", problemCode);
        }
        return failure.build();
    }

    private static String startBody(String params) {
        return "{\"runId\":\"" + ProcessRunId.random().value()
                + "\",\"processCode\":\"numbers\",\"routing\":{\"version\":\"v1\"},\"params\":" + params + "}";
    }

    private void assertNumbers() {
        var processes = new DurableProcessRuntimeManager(store, new InMemoryDurableProcessRuntimeCache(),
                new DurableInterpretedProgramCompiler(), ProcessDefinitionConfig.defaults(), getClass()
                    .getClassLoader(), 32, DurableVersionDefinitionSource.empty());
        Map<String, Object> values = new RunContinuationCodec()
            .decode(submitted.continuation().payload(), submitted.rootProcess().processId(),
                    processes::loadValueSerializer)
            .invocations()
            .get(0)
            .continuation()
            .frontiers()
            .get(0)
            .variables();
        assertThat(values.get("value")).isInstanceOf(Double.class);
        assertThat(Double.doubleToRawLongBits((Double) values.get("value"))).isEqualTo(Long.MIN_VALUE);
        assertThat(values.get("amount")).isEqualTo(new BigDecimal("1.00"));
        assertThat(values.get("id")).isEqualTo(9007199254740993L);
    }
}
