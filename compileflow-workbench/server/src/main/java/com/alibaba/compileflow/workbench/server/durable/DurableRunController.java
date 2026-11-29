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

import java.util.Objects;
import com.alibaba.compileflow.durable.api.DurableOperatorService;
import com.alibaba.compileflow.durable.api.DurableProcessEngine;
import com.alibaba.compileflow.durable.api.command.PauseRunCommand;
import com.alibaba.compileflow.durable.api.command.ResolveEffectCommand;
import com.alibaba.compileflow.durable.api.command.ResolveOutboxEventCommand;
import com.alibaba.compileflow.durable.api.command.ResumeRunCommand;
import com.alibaba.compileflow.durable.api.work.ActiveWorkCursor;
import com.alibaba.compileflow.durable.api.work.ActiveWorkPage;
import com.alibaba.compileflow.durable.api.work.ActiveWorkQuery;
import com.alibaba.compileflow.durable.api.audit.AuditPrincipal;
import com.alibaba.compileflow.durable.api.outbox.OutboxEventCursor;
import com.alibaba.compileflow.durable.api.outbox.OutboxEventPage;
import com.alibaba.compileflow.durable.api.outbox.OutboxEventQuery;
import com.alibaba.compileflow.durable.api.outbox.OutboxEventStatus;
import com.alibaba.compileflow.durable.api.run.ProcessRun;
import com.alibaba.compileflow.durable.api.run.ProcessRunCursor;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.api.run.ProcessRunPage;
import com.alibaba.compileflow.durable.api.run.ProcessRunQuery;
import com.alibaba.compileflow.durable.api.run.ProcessRunStatus;
import com.alibaba.compileflow.durable.api.timeline.ProcessTimelineCursor;
import com.alibaba.compileflow.durable.api.timeline.ProcessTimelineQuery;
import com.alibaba.compileflow.durable.runtime.json.DurableJsonCommands;
import com.alibaba.compileflow.engine.AliasRoutingOptions;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.workbench.server.api.ApiProblemException;
import com.alibaba.compileflow.workbench.server.api.RequestValueParser;
import com.alibaba.compileflow.workbench.server.config.CompileFlowWorkbenchServerProperties;
import com.alibaba.compileflow.workbench.server.config.WorkbenchExecutionProperties;
import com.alibaba.compileflow.workbench.server.security.ServerIdentity;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.Map;
import java.util.Set;
import com.alibaba.compileflow.workbench.server.config.ConditionalOnWorkbenchExecution;
import com.alibaba.compileflow.workbench.server.config.WorkbenchExecutionProperties.Target;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Thin paired-Workbench transport over the native Durable Run and Operator contracts.
 */
@RestController
@RequestMapping("/api/durable")
@ConditionalOnWorkbenchExecution(Target.DURABLE)
public final class DurableRunController {
    private final DurableProcessEngine engine;
    private final DurableOperatorService operator;
    private final DurableJsonCommands jsonCommands;
    private final DurableRequestMetadataReader requestMetadata;
    private final WorkbenchExecutionProperties policy;
    private final DurableRequestLimits limits;
    private final AuditPrincipal actor;
    private final boolean previewEnabled;

    public DurableRunController(DurableProcessEngine engine, DurableJsonCommands jsonCommands,
            DurableRequestMetadataReader requestMetadata, WorkbenchExecutionProperties policy,
            DurableRequestLimits limits, ServerIdentity identity, CompileFlowWorkbenchServerProperties server) {
        this.engine = engine;
        this.operator = Objects.requireNonNull(engine.operator(), "engine.operator()");
        this.jsonCommands = jsonCommands;
        this.requestMetadata = requestMetadata;
        this.policy = policy;
        this.limits = limits;
        this.actor = new AuditPrincipal(identity.principal());
        this.previewEnabled = server.getPreviewExecution().isEnabled();
    }

    @PostMapping(value = "/runs", consumes = {MediaType.APPLICATION_JSON_VALUE, "application/*+json"})
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(
            operationId = "startDurableRun",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(
                    required = true,
                    content = @Content(
                            mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = DurableRequests.Start.class))))
    public ResponseEntity<DurableRunResponse> start(@RequestBody byte[] requestJson) {
        allowed(policy.admissionEnabled(), "New Run admission is disabled");
        DurableRequests.Start request = requestMetadata.start(requestJson);
        request.routing().validatePersistedInvocation();
        ProcessRunId id = new ProcessRunId(request.runId());
        return limits.admit(() -> accepted(
                request.routing().version() != null
                ? jsonCommands.start(id,
                        ProcessRef.version(ProcessRef.DEFAULT_NAMESPACE, request.processCode(),
                                request.routing().version()), requestJson)
                : jsonCommands.start(id,
                        ProcessRef.alias(ProcessRef.DEFAULT_NAMESPACE, request.processCode(), request
                            .routing()
                            .alias()),
                        new AliasRoutingOptions(request.routing().routingKey(), request.routing().attributes()),
                        requestJson)));
    }

    @PostMapping(value = "/preview-runs", consumes = {MediaType.APPLICATION_JSON_VALUE, "application/*+json"})
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(
            operationId = "startDurablePreviewRun",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(
                    required = true,
                    content = @Content(
                            mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = DurableRequests.Preview.class))))
    public ResponseEntity<DurableRunResponse> preview(@RequestBody byte[] requestJson) {
        allowed(policy.admissionEnabled(), "New Run admission is disabled");
        allowed(previewEnabled && policy.environment() == WorkbenchExecutionProperties.Environment.PREVIEW,
                "Draft Runs require a dedicated PREVIEW host with isolated storage and workers");
        DurableRequests.Preview request = requestMetadata.preview(requestJson);
        ProcessRunId id = new ProcessRunId(request.runId());
        ProcessDefinition definition = ProcessDefinition.inline(request.modelType(), request.code(), request.xml());
        return limits.admit(() -> accepted(jsonCommands.start(id, definition, requestJson)));
    }

    @GetMapping("/runs")
    @Operation(operationId = "listDurableRuns")
    public DurablePageResponse<DurableRunResponse> list(@RequestParam(required = false) String code,
            @RequestParam(required = false) Set<ProcessRunStatus> statuses,
            @RequestParam(required = false) String cursor,
            @Parameter(schema = @Schema(
                    type = "integer", format = "int32", minimum = "1", maximum = "200", defaultValue = "20")) @RequestParam(
                    defaultValue = "20") int limit) {
        ProcessRunQuery query = new ProcessRunQuery(ProcessRef.DEFAULT_NAMESPACE, code, statuses,
                cursor == null ? null : new ProcessRunCursor(cursor), limit);
        return limits.query(() -> {
            ProcessRunPage page = engine.listRuns(query);
            return new DurablePageResponse<>(page.items().stream().map(DurableRunResponse::from).toList(),
                    page.nextCursor() == null ? null : page.nextCursor().value());
        });
    }

    @GetMapping("/runs/{runId}")
    @Operation(operationId = "getDurableRun")
    public DurableRunResponse get(@PathVariable String runId) {
        return limits.query(() -> DurableRunResponse.from(requireRun(runId)));
    }

    @GetMapping("/runs/{runId}/definition")
    @Operation(operationId = "getDurableRunDefinition")
    public DurableRunDefinitionResponse definition(@PathVariable String runId) {
        return limits.query(() -> operator
            .getRunDefinition(requireRun(runId).runId())
            .map(DurableRunDefinitionResponse::from)
            .orElseThrow(() -> ApiProblemException.notFound("Run source was not found or has been retained away")));
    }

    @GetMapping("/runs/{runId}/result")
    @Operation(operationId = "getDurableRunResult")
    public DurableRunResultResponse result(@PathVariable String runId) {
        allowed(policy.resultsEnabled(), "Run result access is disabled");
        return limits.query(() -> DurableRunResultResponse.from(engine.getRunResult(requireRun(runId).runId())));
    }

    @GetMapping("/runs/{runId}/timeline")
    @Operation(operationId = "listDurableRunTimeline")
    public DurableTimelineResponse timeline(@PathVariable String runId, @RequestParam(required = false) String cursor,
            @Parameter(schema = @Schema(
                    type = "integer", format = "int32", minimum = "1", maximum = "200", defaultValue = "50")) @RequestParam(
                    defaultValue = "50") int limit) {
        return limits.query(() -> DurableTimelineResponse.from(operator.listTimeline(
                new ProcessTimelineQuery(requireRun(runId).runId(),
                        cursor == null ? null : new ProcessTimelineCursor(cursor), limit))));
    }

    @GetMapping("/runs/{runId}/active-work")
    @Operation(operationId = "listDurableActiveWork")
    public DurablePageResponse<DurableActiveWorkResponse> activeWork(@PathVariable String runId,
            @RequestParam(required = false) String cursor,
            @Parameter(schema = @Schema(
                    type = "integer", format = "int32", minimum = "1", maximum = "200", defaultValue = "50")) @RequestParam(
                    defaultValue = "50") int limit) {
        return limits.query(() -> {
            ActiveWorkPage page = operator.listActiveWork(
                    new ActiveWorkQuery(requireRun(runId).runId(), cursor == null ? null : new ActiveWorkCursor(cursor),
                            limit));
            return new DurablePageResponse<>(page.items().stream().map(DurableActiveWorkResponse::from).toList(),
                    page.nextCursor() == null ? null : page.nextCursor().value());
        });
    }

    @PostMapping("/runs/{runId}/cancel")
    @Operation(operationId = "cancelDurableRun")
    public DurableRunResponse cancel(@PathVariable String runId) {
        allowed(policy.operatorEnabled(), "Run operations are disabled");
        return limits.operate(() -> DurableRunResponse.from(engine.cancel(requireRun(runId).runId())));
    }

    @PostMapping("/runs/{runId}/pause")
    @Operation(operationId = "pauseDurableRun")
    public DurableRunResponse pause(@PathVariable String runId, @Valid @RequestBody DurableRequests.Control request) {
        allowed(policy.operatorEnabled(), "Run operations are disabled");
        long revision =
                RequestValueParser.requiredDecimalLong(request.expectedControlRevision(), "expectedControlRevision", 0);
        return limits.operate(() -> DurableRunResponse.from(operator.pauseRun(
                new PauseRunCommand(requireRun(runId).runId(), revision, actor, request.reason(),
                        request.auditContextId()))));
    }

    @PostMapping("/runs/{runId}/resume")
    @Operation(operationId = "resumeDurableRun")
    public DurableRunResponse resume(@PathVariable String runId, @Valid @RequestBody DurableRequests.Control request) {
        allowed(policy.operatorEnabled(), "Run operations are disabled");
        long revision =
                RequestValueParser.requiredDecimalLong(request.expectedControlRevision(), "expectedControlRevision", 0);
        return limits.operate(() -> DurableRunResponse.from(operator.resumeRun(
                new ResumeRunCommand(requireRun(runId).runId(), revision, actor, request.reason(),
                        request.auditContextId()))));
    }

    @PostMapping(
            value = "/runs/{runId}/effects/{effectId}/resolve",
            consumes = {MediaType.APPLICATION_JSON_VALUE, "application/*+json"})
    @Operation(
            operationId = "resolveDurableEffect",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(
                    required = true,
                    content = @Content(
                            mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = DurableRequests.Effect.class))))
    public DurableRunResponse resolveEffect(@PathVariable String runId, @PathVariable String effectId,
            @RequestBody byte[] requestJson) {
        allowed(policy.operatorEnabled(), "Effect resolution is disabled");
        DurableRequests.Effect request = requestMetadata.effect(requestJson);
        long revision =
                RequestValueParser.requiredDecimalLong(request.expectedReviewRevision(), "expectedReviewRevision", 0);
        return limits.operate(() -> DurableRunResponse.from(jsonCommands.resolveEffect(new ResolveEffectCommand(requireRun(
                                runId)
                            .runId(), effectId, revision, request.decision(), Map.of(), actor, request.reason(),
                        request.auditContextId()), requestJson)));
    }

    @GetMapping("/outbox")
    @Operation(operationId = "listDurableOutbox")
    public DurablePageResponse<DurableOutboxResponse> outbox(@RequestParam(required = false) String code,
            @RequestParam(required = false) Set<OutboxEventStatus> statuses,
            @RequestParam(required = false) String cursor,
            @Parameter(schema = @Schema(
                    type = "integer", format = "int32", minimum = "1", maximum = "200", defaultValue = "20")) @RequestParam(
                    defaultValue = "20") int limit) {
        OutboxEventQuery query = new OutboxEventQuery(ProcessRef.DEFAULT_NAMESPACE, code, statuses,
                cursor == null ? null : new OutboxEventCursor(cursor), limit);
        return limits.query(() -> {
            OutboxEventPage page = operator.listOutboxEvents(query);
            return new DurablePageResponse<>(page.items().stream().map(DurableOutboxResponse::from).toList(),
                    page.nextCursor() == null ? null : page.nextCursor().value());
        });
    }

    @PostMapping("/runs/{runId}/outbox/{eventId}/resolve")
    @Operation(operationId = "resolveDurableOutbox")
    public DurableOutboxResponse resolveOutbox(@PathVariable String runId, @PathVariable String eventId,
            @Valid @RequestBody DurableRequests.Outbox request) {
        allowed(policy.operatorEnabled(), "Outbox resolution is disabled");
        long revision = RequestValueParser.requiredDecimalLong(request.expectedRevision(), "expectedRevision", 0);
        return limits.operate(() -> {
            return DurableOutboxResponse.from(operator.resolveOutboxEvent(
                    new ResolveOutboxEventCommand(requireRun(runId).runId(), eventId, revision, request.decision(),
                            actor, request.reason(), request.auditContextId())));
        });
    }

    private ProcessRun requireRun(String value) {
        ProcessRun run = engine
            .getRun(new ProcessRunId(value))
            .orElseThrow(() -> ApiProblemException.notFound("Run was not found or has been retained away"));
        if (!ProcessRef.DEFAULT_NAMESPACE.equals(run.namespace())) {
            throw ApiProblemException.notFound("Run is outside this Workbench namespace");
        }
        return run;
    }

    private static ResponseEntity<DurableRunResponse> accepted(ProcessRun run) {
        return ResponseEntity
            .accepted()
            .location(URI.create("/api/durable/runs/" + run.runId().value()))
            .header("Retry-After", "1")
            .body(DurableRunResponse.from(run));
    }

    private static void allowed(boolean allowed, String detail) {
        if (!allowed) {
            throw ApiProblemException.of(HttpStatus.FORBIDDEN, "DURABLE_OPERATION_DISABLED", "Operation disabled",
                    detail);
        }
    }
}
