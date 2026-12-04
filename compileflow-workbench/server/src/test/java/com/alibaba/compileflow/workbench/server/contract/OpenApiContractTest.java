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
package com.alibaba.compileflow.workbench.server.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.alibaba.compileflow.deploy.spring.boot.autoconfigure.properties.CompileFlowDeploymentProperties;
import com.alibaba.compileflow.durable.api.DurableOperatorService;
import com.alibaba.compileflow.durable.api.DurableProcessEngine;
import com.alibaba.compileflow.durable.api.run.ActiveWorkSummary;
import com.alibaba.compileflow.durable.api.outbox.OutboxEvent;
import com.alibaba.compileflow.durable.api.outbox.OutboxEventStatus;
import com.alibaba.compileflow.durable.api.run.ProcessRunControlState;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.api.run.ProcessRunRetryState;
import com.alibaba.compileflow.durable.api.run.ProcessRunTermination;
import com.alibaba.compileflow.durable.api.run.ProcessStopPolicy;
import com.alibaba.compileflow.durable.api.run.RunRetryCode;
import com.alibaba.compileflow.durable.api.timeline.ProcessTimelineCursor;
import com.alibaba.compileflow.durable.api.timeline.ProcessTimelinePage;
import com.alibaba.compileflow.durable.runtime.DurableJsonCommands;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.workbench.server.config.CompileFlowWorkbenchServerProperties;
import com.alibaba.compileflow.workbench.server.config.WorkbenchExecutionProperties;
import com.alibaba.compileflow.workbench.server.deployment.CanaryHealthService;
import com.alibaba.compileflow.workbench.server.deployment.DeploymentController;
import com.alibaba.compileflow.workbench.server.deployment.DeploymentEventView;
import com.alibaba.compileflow.workbench.server.deployment.DeploymentEventListResponse;
import com.alibaba.compileflow.workbench.server.deployment.DeploymentService;
import com.alibaba.compileflow.workbench.server.durable.DurablePageResponse;
import com.alibaba.compileflow.workbench.server.durable.DurableRunResponse;
import com.alibaba.compileflow.workbench.server.durable.DurableTimelineResponse;
import com.alibaba.compileflow.workbench.server.durable.DurableOutboxResponse;
import com.alibaba.compileflow.workbench.server.durable.DurableRequestLimits;
import com.alibaba.compileflow.workbench.server.durable.DurableRequestMetadataReader;
import com.alibaba.compileflow.workbench.server.durable.DurableRunController;
import com.alibaba.compileflow.workbench.server.execution.ExecutionCapabilitiesController;
import com.alibaba.compileflow.workbench.server.execution.async.AsyncInvocationDeadLetterRequeueRequest;
import com.alibaba.compileflow.workbench.server.security.ServerIdentity;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.headers.Header;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.info.License;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mockito;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(properties = {"springdoc.api-docs.enabled=true", "springdoc.api-docs.version=OPENAPI_3_1",
        "springdoc.paths-to-match=/api/**",
        "springdoc.default-consumes-media-type=application/json",
        "springdoc.default-produces-media-type=application/json"})
@ActiveProfiles("test")
@Import(OpenApiContractTest.ContractConfiguration.class)
class OpenApiContractTest {
    private static final String UPDATE_PROPERTY = "compileflow.openapi.update";
    private static final String CONTRACT_PATH = "docs/specs/openapi/compileflow-workbench-server.openapi.json";
    private static final Pattern OPERATION_ID_PATTERN =
            Pattern.compile("operationId[^A-Za-z0-9]+([A-Za-z][A-Za-z0-9_]*)");
    private static final ObjectMapper CANONICAL_MAPPER = JsonMapper
        .builder()
        .enable(SerializationFeature.INDENT_OUTPUT)
        .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
        .build();
    @Autowired
    private WebApplicationContext applicationContext;
    private MockMvc mockMvc;

    private static String canonicalize(String json) throws Exception {
        Object value = CANONICAL_MAPPER.readValue(json, Object.class);
        return CANONICAL_MAPPER.writeValueAsString(value) + System.lineSeparator();
    }

    private static Path repositoryRoot() {
        Path current = Path.of("").toAbsolutePath().normalize();
        while (current != null) {
            if (Files.isRegularFile(current.resolve("pom.xml"))
                    && Files.isRegularFile(current.resolve("compileflow-workbench/server/pom.xml"))
                    && Files.isDirectory(current.resolve("compileflow-workbench"))) {
                return current;
            }
            current = current.getParent();
        }
        throw new IllegalStateException("CompileFlow repository root was not found");
    }

    private static List<String> operationIds(String openApiJson) {
        List<String> result = new ArrayList<>();
        Matcher matcher = OPERATION_ID_PATTERN.matcher(openApiJson);
        while (matcher.find()) {
            result.add(matcher.group(1));
        }
        return result;
    }

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(applicationContext).build();
    }

    @Test
    void generatedDescriptionMatchesCommittedContract() throws Exception {
        String generated = mockMvc
            .perform(get("/v3/api-docs"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString(StandardCharsets.UTF_8);
        String canonical = canonicalize(generated);
        Path contract = repositoryRoot().resolve(CONTRACT_PATH);
        List<String> operationIds = operationIds(canonical);

        assertThat(operationIds)
            .isNotEmpty()
            .doesNotHaveDuplicates()
            .doesNotContain("get", "list", "execute", "export", "health", "status")
            .allSatisfy(operationId -> assertThat(operationId).doesNotMatch(".*_\\d+$"));

        if (Boolean.getBoolean(UPDATE_PROPERTY)) {
            Files.createDirectories(contract.getParent());
            Files.writeString(contract, canonical, StandardCharsets.UTF_8);
        }

        assertThat(contract).as("Run with -D%s=true to regenerate %s", UPDATE_PROPERTY, CONTRACT_PATH).isRegularFile();
        assertThat(canonical).isEqualTo(Files.readString(contract, StandardCharsets.UTF_8));
    }

    @Test
    void workbenchDoesNotAcceptApplicationWaitCallbacks() throws Exception {
        mockMvc
            .perform(post("/api/durable/wait-completions")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"backend-only\",\"result\":{}}"))
            .andExpect(status().isNotFound());
    }

    @ParameterizedTest
    @CsvSource({"execute,routing must contain exactly one of version or alias",
            "async-invocations,routing with exactly one of version or alias is required"})
    void managedExecutionsRequireBodiesAndKeepMissingBodyProblemDetails(String operation, String detail)
            throws Exception {
        mockMvc
            .perform(post("/api/processes/order.approve/" + operation))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
            .andExpect(jsonPath("$.detail").value(detail));
        String generated = mockMvc
            .perform(get("/v3/api-docs"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString(StandardCharsets.UTF_8);
        var requestBody = CANONICAL_MAPPER
            .readTree(generated)
            .path("paths")
            .path("/api/processes/{code}/" + operation)
            .path("post")
            .path("requestBody");
        assertThat(requestBody.has("required")).isTrue();
        assertThat(requestBody.path("required").booleanValue()).isTrue();
    }

    @Test
    void processImportsRejectMissingAndEmptyMultipartFiles() throws Exception {
        mockMvc
            .perform(multipart("/api/processes/import"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mockMvc
            .perform(multipart("/api/processes/import")
                .file(new MockMultipartFile("file", "process.xml", MediaType.APPLICATION_XML_VALUE, new byte[0])))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
            .andExpect(jsonPath("$.detail").value("Imported XML file must not be empty"));
    }

    @Test
    void processImportContractRequiresMultipartBodyAndFile() throws Exception {
        String generated = mockMvc
            .perform(get("/v3/api-docs"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString(StandardCharsets.UTF_8);
        var requestBody = CANONICAL_MAPPER
            .readTree(generated)
            .path("paths")
            .path("/api/processes/import")
            .path("post")
            .path("requestBody");
        assertThat(requestBody.path("required").booleanValue()).isTrue();
        var schema = requestBody.path("content").path(MediaType.MULTIPART_FORM_DATA_VALUE).path("schema");
        assertThat(StreamSupport
            .stream(schema.path("required").spliterator(), false)
            .map(JsonNode::stringValue)
            .toList())
            .contains("file");
        var file = schema.path("properties").path("file");
        assertThat(file.path("type").stringValue()).isEqualTo("string");
        assertThat(file.path("format").stringValue()).isEqualTo("binary");
    }

    @Test
    void missingRequiredIdempotencyHeaderUsesProblemContract() throws Exception {
        mockMvc
            .perform(post("/api/deployments").contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
            .andExpect(jsonPath("$.detail").value("Idempotency-Key is required"));
    }

    @ParameterizedTest
    @CsvSource({"/api/execution-logs/export,post,text/csv", "/api/processes/{code}/export,get,application/xml"})
    void exportsDescribeRawDownloadsRatherThanBase64(String path, String method, String mediaType) throws Exception {
        String generated = mockMvc
            .perform(get("/v3/api-docs"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString(StandardCharsets.UTF_8);
        var schema = CANONICAL_MAPPER
            .readTree(generated)
            .path("paths")
            .path(path)
            .path(method)
            .path("responses")
            .path("200")
            .path("content")
            .path(mediaType)
            .path("schema");

        assertThat(schema.isMissingNode()).as("Download schema for %s %s", method, path).isFalse();
        assertThat(schema.path("type").stringValue()).isEqualTo("string");
        assertThat(schema.path("format").stringValue()).isEqualTo("binary");
        assertThat(schema.has("contentEncoding")).as("Raw downloads must not require base64 decoding").isFalse();
    }

    @Test
    void firstDeploymentEventResponseMatchesRequiredNullableFields() throws Exception {
        var event = new DeploymentEventView("1", "1", "CANARY_STARTED", null, "in_progress", 1000, "operator", null,
                "2026-10-14T00:00:00Z");
        var schemaJson = mockMvc.perform(get("/v3/api-docs")).andReturn().getResponse().getContentAsString();
        var schema =
                CANONICAL_MAPPER.readTree(schemaJson).path("components").path("schemas").path("DeploymentEventView");
        var deployments = Mockito.mock(DeploymentService.class);
        Mockito
            .when(deployments.getDeploymentEvents("rollout-1", 0L, 20))
            .thenReturn(Optional.of(new DeploymentEventListResponse(List.of(event), false, null)));
        var controller = new DeploymentController(deployments, Mockito.mock(CanaryHealthService.class));
        String response = MockMvcBuilders
            .standaloneSetup(controller)
            .build()
            .perform(get("/api/deployments/rollout-1/events"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
        var payload = CANONICAL_MAPPER.readTree(response).path("data").get(0);
        for (var required : schema.path("required")) {
            assertThat(payload.has(required.stringValue())).as("Required field %s", required.stringValue()).isTrue();
        }
        for (String field : List.of("fromPhase", "reason")) {
            assertThat(payload.path(field).isNull()).isTrue();
            var allowedTypes = schema.path("properties").path(field).path("type");
            assertThat(allowedTypes.isArray()).isTrue();
            List<String> types = new ArrayList<>();
            allowedTypes.forEach(type -> types.add(type.stringValue()));
            assertThat(types).containsExactlyInAnyOrder("string", "null");
        }
    }

    @ParameterizedTest
    @CsvSource({"PROCESS,EMBEDDED,LOCAL_EXECUTABLE", "PROCESS,DISTRIBUTED,AUTHORITY_VISIBLE",
            "PROCESS,AUTHORITY,AUTHORITY_VISIBLE", "DURABLE,AUTHORITY,AUTHORITY_VISIBLE"})
    void routeCompletionReflectsDeploymentTopology(WorkbenchExecutionProperties.Target target,
            CompileFlowDeploymentProperties.Topology topology,
            ExecutionCapabilitiesController.RouteCompletion expected) {
        var execution = Mockito.mock(WorkbenchExecutionProperties.class);
        Mockito.when(execution.target()).thenReturn(target);
        Mockito.when(execution.environment()).thenReturn(WorkbenchExecutionProperties.Environment.PRODUCTION);
        var deployment = Mockito.mock(CompileFlowDeploymentProperties.class);
        Mockito.when(deployment.getTopology()).thenReturn(topology);
        new ApplicationContextRunner()
            .withBean(WorkbenchExecutionProperties.class, () -> execution)
            .withBean(CompileFlowWorkbenchServerProperties.class, () -> applicationContext.getBean(
                    CompileFlowWorkbenchServerProperties.class))
            .withBean(CompileFlowDeploymentProperties.class, () -> deployment)
            .withUserConfiguration(ExecutionCapabilitiesController.class)
            .run(context -> assertThat(context
                .getBean(ExecutionCapabilitiesController.class)
                .capabilities()
                .routeCompletion())
                .isEqualTo(expected));
    }

    @Test
    void durableActiveWorkSchemasRequireMetadataAndOmitAbsentOptionalFields() throws Exception {
        String generated = mockMvc
            .perform(get("/v3/api-docs"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
        var schemas = CANONICAL_MAPPER.readTree(generated).path("components").path("schemas");
        var response = schemas.path("DurableActiveWorkResponse");
        assertThat(response.has("properties")).isFalse();
        assertThat(response.has("required")).isFalse();
        assertThat(response.path("oneOf").size()).isEqualTo(3);
        for (int i = 0; i < 3; i++) {
            var variant = response.path("oneOf").get(i);
            assertThat(stringValues(variant.path("required")))
                .containsExactlyInAnyOrder("kind", List.of("waitOccurrence", "timer", "effect").get(i));
            assertThat(stringValues(variant.path("properties").path("kind").path("enum")))
                .containsExactly(List.of("WAIT", "TIMER", "EFFECT").get(i));
            assertThat(variant.path("not").path("anyOf").size()).isEqualTo(2);
            assertThat(variant.path("type").stringValue()).isEqualTo("object");
            assertThat(variant.path("properties").size()).isEqualTo(2);
            assertThat(variant
                .path("properties")
                .path(List.of("waitOccurrence", "timer", "effect").get(i))
                .path("$ref")
                .stringValue())
                .isEqualTo(
                        "#/components/schemas/" + List
                            .of("DurableActiveWait", "DurableActiveTimer", "DurableActiveEffect")
                            .get(i));
        }

        assertActiveWorkSchema(schemas.path("DurableActiveWait"),
                List.of("frontierId", "elementId", "occurrenceSequence", "createdAt"), List.of("event", "dueAt"));
        assertActiveWorkSchema(schemas.path("DurableActiveTimer"),
                List.of("frontierId", "elementId", "occurrenceSequence", "createdAt", "dueAt"), List.of());
        assertActiveWorkSchema(schemas.path("DurableActiveEffect"),
                List.of("effectId", "frontierId", "elementId", "status", "occurrenceSequence", "dispatchAttempts",
                        "reconcileAttempts", "reviewRevision"),
                List.of("unknownSince", "readinessCode", "nextAttemptAt", "reviewRequiredAt", "reviewReason"));
        for (String schema : List.of("DurableActiveWait", "DurableActiveTimer")) {
            for (String field : List.of("createdAt", "dueAt")) {
                assertThat(schemas.path(schema).path("properties").path(field).path("format").stringValue()).isEqualTo(
                        "date-time");
            }
        }
        for (String field : List.of("unknownSince", "nextAttemptAt", "reviewRequiredAt")) {
            assertThat(schemas
                .path("DurableActiveEffect")
                .path("properties")
                .path(field)
                .path("format")
                .stringValue())
                .isEqualTo("date-time");
        }
    }

    @Test
    void requestSchemasMatchStrictEnvelopesAndNullableBusinessMaps() throws Exception {
        String generated = mockMvc
            .perform(get("/v3/api-docs"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
        var schemas = CANONICAL_MAPPER.readTree(generated).path("components").path("schemas");
        for (String name :
                List.of("AsyncInvocationRequeueRequest", "AsyncInvocationDeadLetterRequeueRequest",
                        "AsyncInvocationRequeueTarget", "ExecutionRoutingRequest", "Start", "Preview", "Effect",
                        "ProcessExecutionRequest", "AsyncInvocationSubmitRequest", "PreviewExecutionRequest")) {
            assertThat(schemas.path(name).path("additionalProperties").isBoolean()).as(name).isTrue();
            assertThat(schemas.path(name).path("additionalProperties").asBoolean()).as(name).isFalse();
        }
        for (String name :
                List.of("Start", "Preview", "ProcessExecutionRequest", "AsyncInvocationSubmitRequest",
                        "PreviewExecutionRequest")) {
            var params = schemas.path(name).path("properties").path("params");
            assertThat(stringValues(params.path("type"))).as(name).containsExactlyInAnyOrder("object", "null");
            assertThat(params.path("additionalProperties").isObject()).as(name).isTrue();
            assertThat(params.path("additionalProperties").isEmpty()).as(name).isTrue();
        }
        for (String name : List.of("ProcessExecutionRequest", "PreviewExecutionRequest", "AsyncInvocationSubmitRequest")) {
            var invocationId = schemas.path(name).path("properties").path("invocationId");
            assertThat(stringValues(invocationId.path("type"))).as(name).containsExactlyInAnyOrder("string", "null");
            assertThat(stringValues(schemas.path(name).path("required"))).as(name).doesNotContain("invocationId");
        }
        assertThat(stringValues(schemas.path("ProcessExecutionRequest").path("required"))).contains("routing");
        assertThat(schemas.path("ExecutionRoutingRequest").path("oneOf").size()).isEqualTo(2);
        var invocations = schemas
            .path("AsyncInvocationDeadLetterRequeueRequest")
            .path("properties")
            .path("invocations");
        assertThat(invocations.path("uniqueItems").asBoolean()).isTrue();
        assertThat(invocations.path("description").stringValue()).contains("invocationId");
        var request = applicationContext
            .getBean(ObjectMapper.class)
            .readValue("{\"invocations\":[{\"invocationId\":\"order:123@host\",\"expectedRedriveCount\":0}]}",
                    AsyncInvocationDeadLetterRequeueRequest.class);
        assertThat(request.invocations().get(0).invocationId())
            .isEqualTo("order:123@host")
            .matches(schemas
                .path("AsyncInvocationRequeueTarget")
                .path("properties")
                .path("invocationId")
                .path("pattern")
                .stringValue());
    }

    @Test
    void durableDomainSchemasRequireEverySerializedProperty() throws Exception {
        String generated = mockMvc
            .perform(get("/v3/api-docs"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
        JsonNode schemas = CANONICAL_MAPPER.readTree(generated).path("components").path("schemas");
        ObjectMapper mapper = applicationContext.getBean(ObjectMapper.class);
        var runId = new ProcessRunId("123e4567-e89b-42d3-a456-426614174000");
        Instant now = Instant.parse("2026-10-30T00:00:00Z");
        Map<String, Object> values = Map.of("ActiveWorkSummary", ActiveWorkSummary.NONE, "DurableRunControl",
                new DurableRunResponse.Control(ProcessRunControlState.ACTIVE, "0"), "ProcessRunRetryState",
                new ProcessRunRetryState(RunRetryCode.TURN_EXECUTION_FAULT, 1, now), "DurableTimelineEvent",
                new DurableTimelineResponse.Event("1", "RUN_ADMITTED", now), "Version",
                ProcessRef.version(ProcessRef.DEFAULT_NAMESPACE, "outbox.contract", "v1"), "DurableOutboxResponse",
                DurableOutboxResponse.from(
                        new OutboxEvent(runId, ProcessRef.DEFAULT_NAMESPACE, "outbox.contract", null,
                                "00000000-0000-4000-8000-000000000020", "RUN_SUCCEEDED", null, OutboxEventStatus.PENDING,
                                0, 0, now, now, null)));
        values.forEach((name, value) -> {
            JsonNode json = mapper.valueToTree(value);
            assertThat(stringValues(schemas.path(name).path("required")))
                .as("Required properties of %s", name)
                .containsExactlyInAnyOrderElementsOf(json.propertyNames());
        });
    }

    @ParameterizedTest
    @CsvSource({"/api/durable/runs,20", "/api/durable/outbox,20",
            "/api/durable/runs/{runId}/timeline,50", "/api/durable/runs/{runId}/active-work,50"})
    void durableListPageSizesDescribeNativeQueryBounds(String path, int defaultLimit) throws Exception {
        String generated = mockMvc
            .perform(get("/v3/api-docs"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
        JsonNode parameters =
                CANONICAL_MAPPER.readTree(generated).path("paths").path(path).path("get").path("parameters");
        JsonNode schema = StreamSupport
            .stream(parameters.spliterator(), false)
            .filter(parameter -> "limit".equals(parameter.path("name").stringValue()))
            .findFirst()
            .orElseThrow()
            .path("schema");
        assertThat(schema.path("type").stringValue()).isEqualTo("integer");
        assertThat(schema.path("minimum").intValue()).isEqualTo(1);
        assertThat(schema.path("maximum").intValue()).isEqualTo(200);
        assertThat(schema.path("default").intValue()).isEqualTo(defaultLimit);
    }

    @Test
    void durableTerminationSchemaRequiresCommittedIdentityAndPolicy() throws Exception {
        String generated = mockMvc
            .perform(get("/v3/api-docs"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
        var schemas = CANONICAL_MAPPER.readTree(generated).path("components").path("schemas");
        var termination = schemas.path("ProcessRunTermination");
        var policy = schemas.path("ProcessStopPolicy");
        assertThat(stringValues(termination.path("required")))
            .containsExactlyInAnyOrder("kind", "requestedAt", "failureCode", "failureMessage", "intentId", "origin",
                    "policy", "drainDeadline", "unresolvedAtSeal");
        assertThat(stringValues(policy.path("required")))
            .containsExactlyInAnyOrder("mode", "drainDuration", "authorizationRef");
        for (String field : List.of("failureCode", "failureMessage", "drainDeadline")) {
            assertThat(stringValues(termination.path("properties").path(field).path("type")))
                .as("Conditional field %s", field)
                .containsExactlyInAnyOrder("string", "null");
        }
        assertThat(stringValues(policy.path("properties").path("drainDuration").path("type")))
            .containsExactlyInAnyOrder("string", "null");
        assertThat(policy.path("properties").path("drainDuration").path("format").stringValue()).isEqualTo("duration");
    }

    @ParameterizedTest
    @CsvSource({"1,PT0.001S", "30000,PT30S", "86400000,PT24H"})
    void durableTerminationSerializationPreservesConditionalFields(long drainMillis, String expectedDuration)
            throws Exception {
        var mapper = applicationContext.getBean(ObjectMapper.class);
        var now = Instant.parse("2026-10-28T00:00:00Z");
        var intent = UUID.fromString("9c5e0324-e6d5-4e93-b7d4-bf3dc3122d3e");
        var cancelled = new ProcessRunTermination(ProcessRunTermination.Kind.CANCELLED, now, null, null, intent,
                "APPLICATION_CANCEL", ProcessStopPolicy.waitConfirmed(), null, List.of());
        JsonNode strict = mapper.readTree(mapper.writeValueAsString(cancelled));
        for (String field : List.of("kind", "requestedAt", "intentId", "origin", "policy", "unresolvedAtSeal")) {
            assertThat(strict.hasNonNull(field)).as("Committed field %s", field).isTrue();
        }
        for (String field : List.of("failureCode", "failureMessage", "drainDeadline")) {
            assertThat(strict.path(field).isNull()).as("Unused field %s", field).isTrue();
        }
        assertThat(strict.path("policy").path("drainDuration").isNull()).isTrue();
        assertThat(strict.path("policy").path("authorizationRef").stringValue()).isEqualTo("kernel-default");

        var failed = new ProcessRunTermination(ProcessRunTermination.Kind.FAILED, now, "PROCESS_FAILED",
                "Process execution failed", intent, "PROCESS_FAILURE",
                ProcessStopPolicy.boundedDrain(Duration.ofMillis(drainMillis), "host-policy-v1"),
                now.plusMillis(drainMillis), List.of(UUID.fromString("7ef90ade-eaae-49ea-a8f7-4326f9cb47f1")));
        JsonNode bounded = mapper.readTree(mapper.writeValueAsString(failed));
        assertThat(bounded.path("failureCode").stringValue()).isEqualTo("PROCESS_FAILED");
        assertThat(bounded.path("failureMessage").stringValue()).isEqualTo("Process execution failed");
        assertThat(bounded.path("drainDeadline").stringValue()).isEqualTo(now.plusMillis(drainMillis).toString());
        JsonNode duration = bounded.path("policy").path("drainDuration");
        assertThat(duration.isString()).isTrue();
        assertThat(duration.stringValue()).isEqualTo(expectedDuration);
        assertThat(bounded.path("unresolvedAtSeal").size()).isEqualTo(1);
    }

    private static void assertActiveWorkSchema(JsonNode schema, List<String> required, List<String> optional) {
        assertThat(schema.path("type").stringValue()).isEqualTo("object");
        assertThat(stringValues(schema.path("required"))).containsExactlyInAnyOrderElementsOf(required);
        assertThat(schema.path("properties").size()).isEqualTo(required.size() + optional.size());
        List<String> fields = new ArrayList<>(required);
        fields.addAll(optional);
        for (String field : fields) {
            var property = schema.path("properties").path(field);
            String expectedType =
                    List.of("dispatchAttempts", "reconcileAttempts").contains(field) ? "integer" : "string";
            // Absent optional fields are omitted; no property accepts an explicit JSON null.
            assertThat(property.path("type").stringValue()).as("Type of %s", field).isEqualTo(expectedType);
            assertThat(property.path("nullable").asBoolean()).as("Nullability of %s", field).isFalse();
        }
    }

    private static List<String> stringValues(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(value -> values.add(value.stringValue()));
        return values;
    }

    @Test
    void draftRevisionsAreOpaqueSnapshotTokens() throws Exception {
        String schemaJson = mockMvc
            .perform(get("/v3/api-docs"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
        var schemas = CANONICAL_MAPPER.readTree(schemaJson).path("components").path("schemas");
        for (String schema :
                List.of("ProcessDefinitionResponse", "ProcessSummaryResponse", "UpdateProcessRequest",
                        "PublishProcessRequest")) {
            String field = schema.endsWith("Response") ? "revision" : "expectedRevision";
            var property = schemas.path(schema).path("properties").path(field);
            assertThat(property.path("type").stringValue()).isEqualTo("string");
            assertThat(property.path("format").stringValue()).isEqualTo("uuid");
        }
    }

    @Test
    void identitiesRevisionsAndSequencesUseExactStringWireTypes() throws Exception {
        String generated = mockMvc
            .perform(get("/v3/api-docs"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
        JsonNode document = CANONICAL_MAPPER.readTree(generated);
        JsonNode schemas = document.path("components").path("schemas");
        int checked = 0;
        for (String name : schemas.propertyNames()) {
            JsonNode properties = schemas.path(name).path("properties");
            for (String field : properties.propertyNames()) {
                if (field.equals("revision") || field.endsWith("Revision") || field.equals("sequence")
                        || field.equals("snapshotSequence") || field.equals("nextAfterSequence")) {
                    JsonNode type = properties.path(field).path("type");
                    assertThat(type.isString() ? List.of(type.stringValue()) : stringValues(type))
                        .as("%s.%s must never pass through a JavaScript number", name, field)
                        .contains("string")
                        .doesNotContain("integer", "number");
                    checked++;
                }
            }
        }
        assertThat(checked).isGreaterThan(25);
        for (JsonNode pathItem : document.path("paths")) {
            for (JsonNode operation : pathItem) {
                for (JsonNode parameter : operation.path("parameters")) {
                    if (List.of("afterSequence", "routeRevision").contains(parameter.path("name").stringValue())) {
                        assertThat(parameter.path("schema").path("type").stringValue()).isEqualTo("string");
                    }
                }
            }
        }
        assertThat(schemas
            .path("DeploymentResponse")
            .path("properties")
            .path("durationMs")
            .path("type")
            .stringValue())
            .isEqualTo("integer");
        assertThat(schemas
            .path("AsyncInvocationResponse")
            .path("properties")
            .path("totalAttemptCount")
            .path("type")
            .stringValue())
            .isEqualTo("integer");
    }

    @Test
    void publishedDirectoryLimitIsAnInteger() throws Exception {
        String schemaJson = mockMvc
            .perform(get("/v3/api-docs"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
        var parameters = CANONICAL_MAPPER
            .readTree(schemaJson)
            .path("paths")
            .path("/api/published-processes")
            .path("get")
            .path("parameters");
        var limit = StreamSupport
            .stream(parameters.spliterator(), false)
            .filter(parameter -> "limit".equals(parameter.path("name").stringValue()))
            .findFirst()
            .orElseThrow()
            .path("schema");
        assertThat(limit.path("type").stringValue()).isEqualTo("integer");
        assertThat(limit.path("minimum").intValue()).isEqualTo(1);
        assertThat(limit.path("maximum").intValue()).isEqualTo(100);
        assertThat(limit.path("default").intValue()).isEqualTo(100);
    }

    @Test
    void apiOperationsShareTheProblemErrorContract() throws Exception {
        String generated = mockMvc
            .perform(get("/v3/api-docs"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString(StandardCharsets.UTF_8);
        var document = CANONICAL_MAPPER.readTree(generated);
        var component = document.path("components").path("responses").path("ApiProblem");
        assertThat(component.path("content").size()).isEqualTo(1);
        assertThat(component
            .path("content")
            .path(MediaType.APPLICATION_PROBLEM_JSON_VALUE)
            .path("schema")
            .path("$ref")
            .stringValue())
            .isEqualTo("#/components/schemas/ApiProblem");
        var schema = document.path("components").path("schemas").path("ApiProblem");
        assertThat(stringValues(schema.path("required")))
            .containsExactlyInAnyOrder("type", "title", "status", "instance", "code");
        assertThat(schema.path("properties").path("detail").path("type").stringValue()).isEqualTo("string");
        assertThat(schema.path("properties").path("detail").path("nullable").asBoolean()).isFalse();
        assertThat(schema.path("additionalProperties").asBoolean()).isTrue();
        var authentication = document.path("components").path("responses").path("ApiAuthenticationProblem");
        assertThat(authentication
            .path("headers")
            .path("WWW-Authenticate")
            .path("schema")
            .path("example")
            .stringValue())
            .isEqualTo("ApiKey realm=\"compileflow-workbench\"");
        int operations = 0;
        for (var item : document.path("paths")) {
            for (var operation : item) {
                if (operation.has("operationId")) {
                    assertThat(operation.path("responses").path("default").path("$ref").stringValue())
                        .as("Default error for %s", operation.path("operationId").stringValue())
                        .isEqualTo("#/components/responses/ApiProblem");
                    assertThat(operation.path("responses").path("401").path("$ref").stringValue())
                        .isEqualTo("#/components/responses/ApiAuthenticationProblem");
                    operations++;
                }
            }
        }
        assertThat(operations).isGreaterThan(0);
        for (String path : List.of("/api/durable/runs", "/api/durable/preview-runs")) {
            assertThat(document.path("paths").path(path).path("post").path("responses").has("202")).isTrue();
        }
        assertThat(document.path("security").get(0).has("ApiKeyAuth")).isTrue();
    }

    @Test
    void sharedProblemDefaultPreservesExplicitResponsesAndExcludesNonApiPaths() {
        var declared = new ApiResponse().description("Operation-specific default");
        var success = new ApiResponse().description("Created");
        var apiResponses = new ApiResponses().addApiResponse("201", success).addApiResponse("default", declared);
        var nonApiResponses = new ApiResponses().addApiResponse("200", new ApiResponse().description("Healthy"));
        var openApi = new OpenAPI()
            .components(new Components())
            .paths(new Paths()
                .addPathItem("/api/example", new PathItem().post(new Operation().responses(apiResponses)))
                .addPathItem("/actuator/health", new PathItem().get(new Operation().responses(nonApiResponses))));

        new ContractConfiguration().apiProblemResponses().customise(openApi);

        assertThat(apiResponses.get("201")).isSameAs(success);
        assertThat(apiResponses.get("default")).isSameAs(declared);
        assertThat(nonApiResponses).containsOnlyKeys("200");
    }

    @Test
    void durablePaginationSchemasRequireNullableContinuations() throws Exception {
        String generated = mockMvc
            .perform(get("/v3/api-docs"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
        JsonNode schemas = CANONICAL_MAPPER.readTree(generated).path("components").path("schemas");
        for (String name :
                List.of("DurablePageResponseDurableRunResponse", "DurablePageResponseDurableActiveWorkResponse",
                        "DurablePageResponseDurableOutboxResponse")) {
            JsonNode page = schemas.path(name);
            assertThat(page.isObject()).as(name).isTrue();
            assertThat(StreamSupport
                .stream(page.path("required").spliterator(), false)
                .map(JsonNode::stringValue)
                .toList())
                .as(name)
                .containsExactlyInAnyOrder("items", "nextCursor");
            assertThat(StreamSupport
                .stream(page.path("properties").path("nextCursor").path("type").spliterator(), false)
                .map(JsonNode::stringValue)
                .toList())
                .as(name)
                .containsExactlyInAnyOrder("string", "null");
        }
        JsonNode timeline = schemas.path("DurableTimelineResponse");
        assertThat(StreamSupport
            .stream(timeline.path("required").spliterator(), false)
            .map(JsonNode::stringValue)
            .toList())
            .containsExactlyInAnyOrder("runId", "snapshotSequence", "items", "nextCursor");
        assertThat(stringValues(timeline.path("properties").path("nextCursor").path("type")))
            .containsExactlyInAnyOrder("string", "null");
        assertThat(schemas.has("ProcessTimelineCursor")).isFalse();
    }

    @Test
    void durablePaginationJsonIncludesNullAndPreservesOpaqueContinuationValues() throws Exception {
        ObjectMapper mapper = applicationContext.getBean(ObjectMapper.class);
        for (String cursor : new String[] {null, "opaque-run-cursor"}) {
            var page = new DurablePageResponse<>(List.of(), cursor);
            JsonNode json = mapper.readTree(mapper.writeValueAsString(page));
            assertThat(json.has("nextCursor")).isTrue();
            if (cursor == null) {
                assertThat(json.path("nextCursor").isNull()).isTrue();
            } else {
                assertThat(json.path("nextCursor").stringValue()).isEqualTo(cursor);
            }
        }
        var id = new ProcessRunId("123e4567-e89b-42d3-a456-426614174000");
        for (String cursor : new String[] {null, "opaque-timeline-cursor"}) {
            var page = DurableTimelineResponse.from(
                    new ProcessTimelinePage(id, 1, List.of(), cursor == null ? null : new ProcessTimelineCursor(cursor)));
            JsonNode json = mapper.readTree(mapper.writeValueAsString(page));
            assertThat(json.has("nextCursor")).isTrue();
            if (cursor == null) {
                assertThat(json.path("nextCursor").isNull()).isTrue();
            } else {
                assertThat(json.path("nextCursor").isString()).isTrue();
                assertThat(json.path("nextCursor").stringValue()).isEqualTo(cursor);
            }
        }
    }

    @Test
    void outboxEventSchemaPreservesNullableMetadata() throws Exception {
        String generated = mockMvc
            .perform(get("/v3/api-docs"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
        JsonNode properties = CANONICAL_MAPPER
            .readTree(generated)
            .path("components")
            .path("schemas")
            .path("DurableOutboxResponse")
            .path("properties");
        for (String field : List.of("occurrenceId", "completedAt")) {
            assertThat(StreamSupport
                .stream(properties.path(field).path("type").spliterator(), false)
                .map(JsonNode::stringValue)
                .toList())
                .as(field)
                .containsExactlyInAnyOrder("string", "null");
        }
        assertThat(properties.path("completedAt").path("format").stringValue()).isEqualTo("date-time");
        JsonNode alternatives = properties.path("processVersion").path("oneOf");
        assertThat(alternatives.size()).isEqualTo(2);
        assertThat(StreamSupport
            .stream(alternatives.spliterator(), false)
            .filter(value -> value.path("$ref").isString()
                    && "#/components/schemas/Version".equals(value.path("$ref").stringValue()))
            .count())
            .isEqualTo(1);
        assertThat(StreamSupport
            .stream(alternatives.spliterator(), false)
            .filter(value -> value.path("type").isString() && "null".equals(value.path("type").stringValue()))
            .count())
            .isEqualTo(1);
    }

    @Test
    void outboxEventJsonIncludesNullsAndPreservesVersionedOccurrenceMetadata() throws Exception {
        ObjectMapper mapper = applicationContext.getBean(ObjectMapper.class);
        var runId = new ProcessRunId("123e4567-e89b-42d3-a456-426614174000");
        Instant createdAt = Instant.parse("2026-10-30T00:00:00Z");
        var pending = new OutboxEvent(runId, ProcessRef.DEFAULT_NAMESPACE, "outbox.contract", null,
                "00000000-0000-4000-8000-000000000020", "RUN_SUCCEEDED", null, OutboxEventStatus.PENDING, 0, 0,
                createdAt, createdAt, null);
        JsonNode pendingJson = mapper.readTree(mapper.writeValueAsString(DurableOutboxResponse.from(pending)));
        for (String field : List.of("processVersion", "occurrenceId", "completedAt")) {
            assertThat(pendingJson.has(field)).as(field).isTrue();
            assertThat(pendingJson.path(field).isNull()).as(field).isTrue();
        }

        ProcessRef.Version version = ProcessRef.version(ProcessRef.DEFAULT_NAMESPACE, "outbox.contract", "v1");
        Instant completedAt = createdAt.plusSeconds(1);
        var delivered = new OutboxEvent(runId, ProcessRef.DEFAULT_NAMESPACE, "outbox.contract", version,
                "00000000-0000-4000-8000-000000000021", "WAIT_COMMITTED", "00000000-0000-4000-8000-000000000022",
                OutboxEventStatus.DELIVERED, 1, 1, createdAt, createdAt, completedAt);
        JsonNode deliveredJson = mapper.readTree(mapper.writeValueAsString(DurableOutboxResponse.from(delivered)));
        JsonNode versionJson = deliveredJson.path("processVersion");
        assertThat(versionJson.isObject()).isTrue();
        assertThat(versionJson.path("namespace").stringValue()).isEqualTo(version.namespace());
        assertThat(versionJson.path("code").stringValue()).isEqualTo(version.code());
        assertThat(versionJson.path("version").stringValue()).isEqualTo(version.version());
        assertThat(deliveredJson.path("occurrenceId").stringValue()).isEqualTo("00000000-0000-4000-8000-000000000022");
        assertThat(deliveredJson.path("completedAt").stringValue()).isEqualTo(completedAt.toString());
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class ContractConfiguration {
        // Describe the union of the two explicit host bindings without enabling both runtimes in production.
        @Bean
        DurableRunController durableContractController(DurableRequestLimits limits,
                DurableRequestMetadataReader metadata, ServerIdentity identity,
                CompileFlowWorkbenchServerProperties server) {
            var engine = Mockito.mock(DurableProcessEngine.class);
            Mockito.when(engine.operator()).thenReturn(Mockito.mock(DurableOperatorService.class));
            return new DurableRunController(engine, Mockito.mock(DurableJsonCommands.class), metadata,
                    WorkbenchExecutionProperties.defaults(), limits, identity, server);
        }

        // This configuration generates the repository's REST contract without annotating domain records.
        @Bean
        OpenApiCustomizer durableDomainSchemas() {
            return openApi -> {
                var schemas = openApi.getComponents().getSchemas();
                // These domain values serialize every property, including explicit nulls.
                for (String name :
                        List.of("ActiveWorkSummary", "ProcessRunRetryState", "Version", "ProcessRunTermination",
                                "ProcessStopPolicy")) {
                    Schema<?> schema = schemas.get(name);
                    schema.setRequired(new ArrayList<>(schema.getProperties().keySet()));
                }
                // Springdoc emits a nullable reference as {$ref, type: null}; JSON Schema needs a union.
                Schema<?> outbox = schemas.get("DurableOutboxResponse");
                Schema<?> version = new Schema<>();
                Schema<?> nullVersion = new Schema<>();
                nullVersion.setTypes(new LinkedHashSet<>(List.of("null")));
                version.setOneOf(List.of(new Schema<>().$ref(outbox.getProperties().get("processVersion").get$ref()),
                        nullVersion));
                outbox.addProperty("processVersion", version);
                Schema<?> termination = schemas.get("ProcessRunTermination");
                for (String field : List.of("failureCode", "failureMessage", "drainDeadline")) {
                    Schema<?> property = termination.getProperties().get(field);
                    property.setTypes(new LinkedHashSet<>(List.of("string", "null")));
                }
                Schema<?> policy = schemas.get("ProcessStopPolicy");
                Schema<?> duration = policy.getProperties().get("drainDuration");
                duration.setTypes(new LinkedHashSet<>(List.of("string", "null")));
                duration.setFormat("duration");
            };
        }

        @Bean
        OpenApiCustomizer transportBoundarySchemas() {
            return openApi -> {
                var schemas = openApi.getComponents().getSchemas();
                var visited = new HashSet<String>();
                // Match strict Jackson envelopes while leaving dynamic business maps open.
                openApi
                    .getPaths()
                    .values()
                    .forEach(path -> path.readOperations().forEach(operation -> {
                        if (operation.getRequestBody() != null && operation.getRequestBody().getContent() != null) {
                            var json = operation.getRequestBody().getContent().get(MediaType.APPLICATION_JSON_VALUE);
                            if (json != null) {
                                closeRequestSchema(json.getSchema(), openApi.getComponents(), visited);
                            }
                        }
                    }));

                Schema<?> routing = schemas.get("ExecutionRoutingRequest");
                for (String name : List.of("version", "alias", "routingKey")) {
                    Schema<?> property = routing.getProperties().get(name);
                    property.setTypes(new LinkedHashSet<>(List.of("string", "null")));
                }
                Schema<?> attributes = routing.getProperties().get("attributes");
                attributes.setTypes(new LinkedHashSet<>(List.of("object", "null")));
                Schema<?> version = selectedRoute("version", "alias");
                Schema<?> emptyKey = nullableSchema("string");
                emptyKey.setMaxLength(0);
                version.addProperty("routingKey", emptyKey);
                Schema<?> emptyAttributes = nullableSchema("object");
                emptyAttributes.setMaxProperties(0);
                version.addProperty("attributes", emptyAttributes);
                routing.setOneOf(List.of(version, selectedRoute("alias", "version")));
                routing.setDescription(
                        "Exactly one nonblank version or alias. routingKey and nonempty attributes require alias.");

                Schema<?> work = schemas.get("DurableActiveWorkResponse");
                var fields = List.of("waitOccurrence", "timer", "effect");
                var kinds = List.of("WAIT", "TIMER", "EFFECT");
                for (int i = 0; i < fields.size(); i++) {
                    String field = fields.get(i);
                    Schema<?> variant = new ObjectSchema().required(List.of("kind", field));
                    variant.addProperty("kind", new StringSchema()._enum(List.of(kinds.get(i))));
                    variant.addProperty(field, work.getProperties().get(field));
                    Schema<?> otherOccurrences = new Schema<>();
                    for (String other : fields) {
                        if (!other.equals(field)) {
                            otherOccurrences.addAnyOfItem(new Schema<>().required(List.of(other)));
                        }
                    }
                    variant.setNot(otherOccurrences);
                    work.addOneOfItem(variant);
                }
                // Keep each variant complete so generated clients retain its required occurrence.
                work.setProperties(null);
                work.setRequired(null);
            };
        }

        private static Schema<?> selectedRoute(String selected, String absent) {
            Schema<?> route = new Schema<>().required(List.of(selected));
            // Match String.trim(): ASCII characters through U+0020 are removed at the boundary.
            route.addProperty(selected, new StringSchema().pattern("[^\\x00-\\x20]"));
            Schema<?> empty = nullableSchema("string");
            empty.setPattern("^[\\x00-\\x20]*$");
            route.addProperty(absent, empty);
            return route;
        }

        private static Schema<?> nullableSchema(String type) {
            Schema<?> schema = new Schema<>();
            schema.setTypes(new LinkedHashSet<>(List.of(type, "null")));
            return schema;
        }

        private static void closeRequestSchema(Schema<?> schema, Components components, Set<String> visited) {
            if (schema == null) {
                return;
            }
            if (schema.get$ref() != null) {
                String reference = schema.get$ref();
                if (reference.startsWith("#/components/schemas/") && visited.add(reference)) {
                    closeRequestSchema(components
                                .getSchemas()
                                .get(reference.substring("#/components/schemas/".length())), components, visited);
                }
            }
            if (schema.getProperties() != null) {
                schema.setAdditionalProperties(false);
                schema
                    .getProperties()
                    .values()
                    .forEach(property -> closeRequestSchema(property, components, visited));
            }
            closeRequestSchema(schema.getItems(), components, visited);
        }

        @Bean
        OpenApiCustomizer apiProblemResponses() {
            return openApi -> {
                var problem = new ObjectSchema();
                problem.setRequired(List.of("type", "title", "status", "instance", "code"));
                problem.addProperty("type", new StringSchema().format("uri-reference"));
                problem.addProperty("title", new StringSchema());
                problem.addProperty("status", new IntegerSchema().format("int32"));
                problem.addProperty("detail", new StringSchema());
                problem.addProperty("instance", new StringSchema().format("uri-reference"));
                problem.addProperty("code", new StringSchema());
                problem.setAdditionalProperties(true);
                openApi.getComponents().addSchemas("ApiProblem", problem);
                openApi
                    .getComponents()
                    .addResponses("ApiProblem",
                            new ApiResponse()
                                .description(
                                        "Application error. When present, the response body uses the shared Problem representation.")
                                .content(new Content()
                                    .addMediaType(MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                                            new io.swagger.v3.oas.models.media.MediaType().schema(new Schema<>()
                                                .$ref("#/components/schemas/ApiProblem")))));
                openApi
                    .getComponents()
                    .addResponses("ApiAuthenticationProblem",
                            new ApiResponse()
                                .description(
                                        "Missing or invalid gateway service credential. Send the private credential in X-API-Key.")
                                .addHeaderObject("WWW-Authenticate",
                                        new Header()
                                            .description(
                                                    "ApiKey challenge for the X-API-Key service authentication scheme.")
                                            .required(true)
                                            .schema(new StringSchema()
                                                .example("ApiKey realm=\"compileflow-workbench\"")))
                                .content(new Content()
                                    .addMediaType(MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                                            new io.swagger.v3.oas.models.media.MediaType().schema(new Schema<>()
                                                .$ref("#/components/schemas/ApiProblem")))));
                openApi.getPaths().forEach((path, item) -> {
                    if (path.startsWith("/api/")) {
                        item.readOperations().forEach(operation -> {
                            operation.getResponses().putIfAbsent("default",
                                    new ApiResponse().$ref("#/components/responses/ApiProblem"));
                            operation.getResponses().putIfAbsent("401",
                                    new ApiResponse().$ref("#/components/responses/ApiAuthenticationProblem"));
                        });
                    }
                });
            };
        }

        @Bean
        OpenAPI compileProcessOpenApi() {
            return new OpenAPI()
                .info(new Info()
                    .title("CompileFlow Workbench Server API")
                    .version("2.0.0")
                    .license(new License()
                        .name("Apache License 2.0")
                        .url("https://www.apache.org/licenses/LICENSE-2.0")))
                .addServersItem(new Server().url("/").description("Current Workbench origin"))
                .components(new Components()
                    .addSecuritySchemes("ApiKeyAuth",
                            new SecurityScheme().type(SecurityScheme.Type.APIKEY).in(SecurityScheme.In.HEADER).name(
                                    "X-API-Key")))
                .addSecurityItem(new SecurityRequirement().addList("ApiKeyAuth"));
        }
    }
}
