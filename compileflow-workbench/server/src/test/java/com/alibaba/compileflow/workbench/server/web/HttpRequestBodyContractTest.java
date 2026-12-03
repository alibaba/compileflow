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
package com.alibaba.compileflow.workbench.server.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.alibaba.compileflow.deploy.api.ProcessDeploymentService;
import com.alibaba.compileflow.engine.ProcessExecutionOptions;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.deploy.controlplane.outbox.RoutingOutboxAdminService;
import com.alibaba.compileflow.workbench.server.config.ServerJacksonConfiguration;
import com.alibaba.compileflow.workbench.server.deployment.CanaryHealthService;
import com.alibaba.compileflow.workbench.server.deployment.DeploymentControlController;
import com.alibaba.compileflow.workbench.server.deployment.DeploymentController;
import com.alibaba.compileflow.workbench.server.deployment.DeploymentService;
import com.alibaba.compileflow.workbench.server.execution.async.AsyncInvocationController;
import com.alibaba.compileflow.workbench.server.execution.async.AsyncInvocationService;
import com.alibaba.compileflow.workbench.server.execution.async.AsyncInvocationSubmitRequest;
import com.alibaba.compileflow.workbench.server.execution.preview.PreviewExecutionController;
import com.alibaba.compileflow.workbench.server.execution.preview.PreviewExecutionService;
import com.alibaba.compileflow.workbench.server.monitoring.ExecutionLogController;
import com.alibaba.compileflow.workbench.server.monitoring.ExecutionLogService;
import com.alibaba.compileflow.workbench.server.monitoring.MonitoringController;
import com.alibaba.compileflow.workbench.server.learn.ExampleCatalogService;
import com.alibaba.compileflow.workbench.server.learn.ExamplesController;
import com.alibaba.compileflow.workbench.server.process.ProcessController;
import com.alibaba.compileflow.workbench.server.process.ProcessDraftService;
import com.alibaba.compileflow.workbench.server.process.ProcessDefinitionPreflightService;
import com.alibaba.compileflow.workbench.server.execution.published.PublishedProcessExecutionService;
import com.alibaba.compileflow.workbench.server.security.ServerIdentity;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Page;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.ByteArrayHttpMessageConverter;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.http.converter.json.ProblemDetailJacksonMixin;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

class HttpRequestBodyContractTest {
    private AsyncInvocationService asyncInvocationService;
    private CanaryHealthService canaryHealthService;
    private RoutingOutboxAdminService routingOutboxAdminService;
    private DeploymentService deploymentService;
    private ExecutionLogService executionLogService;
    private PublishedProcessExecutionService executionService;
    private PreviewExecutionService previewExecutionService;
    private ProcessDraftService processDraftService;
    private ProcessDefinitionPreflightService preflightService;
    private ProcessDeploymentService processDeploymentService;
    private ExampleCatalogService exampleCatalogService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        asyncInvocationService = mock(AsyncInvocationService.class);
        canaryHealthService = mock(CanaryHealthService.class);
        routingOutboxAdminService = mock(RoutingOutboxAdminService.class);
        deploymentService = mock(DeploymentService.class);
        executionLogService = mock(ExecutionLogService.class);
        executionService = mock(PublishedProcessExecutionService.class);
        previewExecutionService = mock(PreviewExecutionService.class);
        processDraftService = mock(ProcessDraftService.class);
        preflightService = mock(ProcessDefinitionPreflightService.class);
        processDeploymentService = mock(ProcessDeploymentService.class);
        exampleCatalogService = mock(ExampleCatalogService.class);
        JsonMapper.Builder jsonMapperBuilder = JsonMapper.builder();
        new ServerJacksonConfiguration().strictJsonMapperBuilderCustomizer().customize(jsonMapperBuilder);
        jsonMapperBuilder.addMixIn(ProblemDetail.class, ProblemDetailJacksonMixin.class);
        JsonMapper jsonMapper = jsonMapperBuilder.build();
        mockMvc = MockMvcBuilders
            .standaloneSetup(new AsyncInvocationController(asyncInvocationService),
                    new DeploymentControlController(routingOutboxAdminService),
                    new DeploymentController(deploymentService, canaryHealthService),
                    new ProcessController(executionService, preflightService, processDraftService,
                            processDeploymentService, mock(ServerIdentity.class)),
                    new ExecutionLogController(executionLogService),
                    new MonitoringController(processDeploymentService, executionLogService),
                    new ExamplesController(exampleCatalogService),
                    new PreviewExecutionController(previewExecutionService))
            .setControllerAdvice(new ApiExceptionHandler())
            .setMessageConverters(new ByteArrayHttpMessageConverter(), new JacksonJsonHttpMessageConverter(jsonMapper))
            .build();
    }

    @ParameterizedTest
    @CsvSource({"code,!draft.payment", "code,draft.payment!", "code,invalid code",
            "invocationId,!inv-1", "invocationId,inv-1!"})
    void rejectsInvalidPreviewIdentityBeforeExecution(String field, String value) throws Exception {
        assertInvalidPreviewIdentity(field, value);
    }

    @ParameterizedTest
    @ValueSource(strings = {"\n", "\r", "\r\n"})
    void rejectsTrailingLineTerminatorsInPreviewInvocationIds(String ending) throws Exception {
        assertInvalidPreviewIdentity("invocationId", "inv-1" + ending);
    }

    private void assertInvalidPreviewIdentity(String field, String value) throws Exception {
        String body = JsonMapper
            .builder()
            .build()
            .writeValueAsString(Map.of("code", field.equals("code") ? value : "draft.payment", "invocationId",
                    field.equals("invocationId") ? value : "inv-1", "modelType", "TBBPM", "xml", "<bpm/>"));
        mockMvc
            .perform(post("/api/executions/preview").contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        verifyNoServiceInteractions();
    }

    @ParameterizedTest
    @ValueSource(strings = {"D800", "DC00", "00A0", "2003", "2007", "202F"})
    void rejectsMalformedOrUnicodeBlankPreviewSourceBeforeExecution(String escapedCodeUnit) throws Exception {
        String body = "{\"code\":\"draft.payment\",\"modelType\":\"TBBPM\",\"xml\":\"\\u" + escapedCodeUnit + "\"}";
        mockMvc
            .perform(post("/api/executions/preview").contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isBadRequest())
            .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        verifyNoServiceInteractions();
    }

    @Test
    void preservesValidPreviewSourceExactlyAtTheHttpBoundary() throws Exception {
        String xml = "  \n<bpm code=\"draft.payment\" name=\"中文" + (char) 0xfffd + "\">\n</bpm>  ";
        String body = JsonMapper
            .builder()
            .build()
            .writeValueAsString(Map.of("code", "draft.payment", "modelType", "TBBPM", "xml", xml));
        mockMvc
            .perform(post("/api/executions/preview").contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isOk());
        verify(previewExecutionService).execute("draft.payment", ProcessModelType.TBBPM, xml, null, Map.of());
    }

    @ParameterizedTest
    @ValueSource(strings = {"""
            {"invocationId":"secret-first","invocationId":"secret-last","params":{},"routing":{"version":"v1"}}
            """,
            """
            {"params":{"nested":{"token":"secret-first","token":"secret-last"}},"routing":{"version":"v1"}}
            """,
            """
            {"params":{"token":"secret-first","to\\u006ben":"secret-last"},"routing":{"version":"v1"}}
            """,
            """
            {"params":{"token":"secret-last"},"routing":{"version":"v1","version":"v2"}}
            """})
    void rejectsDuplicateJsonObjectNamesBeforeExecution(String body) throws Exception {
        // Prove the fixture is valid JSON independently of the server's stricter reader.
        JsonMapper
            .builder()
            .disable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .disable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
            .build()
            .readTree(body);
        String response = mockMvc
            .perform(post("/api/processes/payment.approve/execute")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(status().isBadRequest())
            .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST_BODY"))
            .andExpect(jsonPath("$.detail").value("The request body is invalid or malformed"))
            .andReturn()
            .getResponse()
            .getContentAsString();
        assertThat(response).doesNotContain("secret-first", "secret-last");
        verifyNoServiceInteractions();
    }

    @Test
    void acceptsUniqueNamesAndTheSameNameInDistinctObjects() throws Exception {
        mockMvc
            .perform(post("/api/processes/payment.approve/execute")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                        """
                    {"params":{"first":{"key":"one"},"second":{"key":"two"}},"routing":{"version":"v1"}}
                    """))
            .andExpect(status().isOk());
        verify(executionService)
            .execute(eq(ProcessRef.version("payment.approve", "v1")),
                    eq(Map.of("first", Map.of("key", "one"), "second", Map.of("key", "two"))),
                    any(ProcessExecutionOptions.class));
    }

    @Test
    void acceptsExplicitNullInvocationIdForPublishedExecution() throws Exception {
        mockMvc
            .perform(post("/api/processes/payment.approve/execute")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"invocationId":null,"routing":{"version":"v1"}}
                    """))
            .andExpect(status().isOk());
        var options = ArgumentCaptor.forClass(ProcessExecutionOptions.class);
        verify(executionService).execute(eq(ProcessRef.version("payment.approve", "v1")), eq(Map.of()),
                options.capture());
        assertThat(options.getValue().getInvocationId()).isNull();
    }

    @Test
    void acceptsExplicitNullInvocationIdForPreview() throws Exception {
        mockMvc
            .perform(post("/api/executions/preview")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                        """
                    {"code":"draft.payment","modelType":"TBBPM","xml":"<bpm/>","invocationId":null}
                    """))
            .andExpect(status().isOk());
        verify(previewExecutionService).execute("draft.payment", ProcessModelType.TBBPM, "<bpm/>", null, Map.of());
    }

    @Test
    void acceptsExplicitNullInvocationIdForAsyncSubmission() throws Exception {
        mockMvc
            .perform(post("/api/processes/payment.approve/async-invocations")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"invocationId":null,"routing":{"version":"v1"}}
                    """))
            .andExpect(status().isAccepted());
        var request = ArgumentCaptor.forClass(AsyncInvocationSubmitRequest.class);
        verify(asyncInvocationService).submit(eq("payment.approve"), request.capture());
        assertThat(request.getValue().invocationId()).isNull();
    }

    @Test
    void rejectsUnknownTopLevelField() throws Exception {
        assertMalformed("/api/processes/payment.approve/execute",
                """
            {
              "routing": {"alias": "production"},
              "unexpected": true
            }
            """);
    }

    @Test
    void rejectsUnknownPreflightModelType() throws Exception {
        assertMalformed("/api/processes/preflight",
                """
            {
              "code": "payment.approve",
              "modelType": "UNKNOWN",
              "xml": "<bpm/>"
            }
            """);
    }

    @Test
    void distinguishesSemanticFieldValidationFromMalformedJson() throws Exception {
        mockMvc
            .perform(post("/api/processes")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                        """
                    {
                      "code": "invalid code",
                      "name": "Invalid",
                      "type": "BPMN"
                    }
                    """))
            .andExpect(status().isBadRequest())
            .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(jsonPath("$.type").value("urn:compileflow:problem:invalid-request"))
            .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
            .andExpect(jsonPath("$.detail")
                .value(
                        "code must start with an ASCII letter or digit and contain only " + "ASCII letters, digits, '.', '_', or '-'"));
        verifyNoServiceInteractions();
    }

    @Test
    void classifiesMissingRequiredFieldAsSemanticValidation() throws Exception {
        mockMvc
            .perform(post("/api/processes")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "name": "Missing code",
                      "type": "BPMN"
                    }
                    """))
            .andExpect(status().isBadRequest())
            .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
            .andExpect(jsonPath("$.detail").value("code is required"));
        verifyNoServiceInteractions();
    }

    @Test
    void distinguishesInvalidInvocationIdFromJsonTypeFailure() throws Exception {
        mockMvc
            .perform(post("/api/processes/payment.approve/execute")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                        """
                    {
                      "invocationId": "invalid id",
                      "routing": {"alias": "production"}
                    }
                    """))
            .andExpect(status().isBadRequest())
            .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
            .andExpect(jsonPath("$.detail")
                .value(
                        "invocationId must start with an ASCII letter or digit and contain only "
                        + "ASCII letters, digits, '.', '_', ':', '@', or '-'"));
        verifyNoServiceInteractions();
    }

    @Test
    void classifiesInvalidAliasRoutingValuesBeforeAdmission() throws Exception {
        for (String operation : java.util.List.of("execute", "async-invocations")) {
            for (Map<String, Object> routing :
                    java.util.List.<Map<String, Object>>of(Map.of("alias", "production", "routingKey",
                                    "private-route".repeat(50)),
                            Map.of("alias", "production", "attributes",
                                    Map.of("__cf_private-attribute", "private-value")),
                            Map.of("alias", "production", "attributes",
                                    java.util.Collections.singletonMap("private-attribute", null)))) {
                String body = JsonMapper.builder().build().writeValueAsString(Map.of("routing", routing));
                String response = mockMvc
                    .perform(post("/api/processes/payment.approve/" + operation)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                    .andReturn()
                    .getResponse()
                    .getContentAsString();
                assertThat(response).doesNotContain("private-route", "private-attribute", "private-value");
            }
        }
        verifyNoServiceInteractions();
    }

    @Test
    void rejectsUnknownRoutingField() throws Exception {
        assertMalformed("/api/processes/payment.approve/async-invocations",
                """
            {
              "routing": {
                "alias": "production",
                "region": "cn-hangzhou"
              }
            }
            """);
    }

    @Test
    void rejectsNonObjectProcessParameters() throws Exception {
        assertMalformed("/api/processes/payment.approve/async-invocations",
                """
            {
              "params": "not-an-object",
              "routing": {"alias": "production"}
            }
            """);
    }

    @Test
    void rejectsScalarCoercionForFixedFields() throws Exception {
        assertMalformed("/api/processes/payment.approve/async-invocations",
                """
            {
              "invocationId": 42,
              "maxAttempts": "2",
              "routing": {"alias": "production"}
            }
            """);
    }

    @Test
    void rejectsFractionalIntegerField() throws Exception {
        assertMalformed("/api/processes/payment.approve/async-invocations",
                """
            {
              "maxAttempts": 1.5,
              "routing": {"alias": "production"}
            }
            """);
    }

    @Test
    void rejectsFractionalCanaryWeightBps() throws Exception {
        mockMvc
            .perform(put("/api/deployments/deploy-1/canary")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "weightBps": 12.5,
                      "expectedRevision": "2"
                    }
                    """))
            .andExpect(status().isBadRequest())
            .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST_BODY"))
            .andExpect(jsonPath("$.detail").value("The request body is invalid or malformed"));
        verifyNoServiceInteractions();
    }

    @Test
    void rejectsNonStringProcessTag() throws Exception {
        assertMalformed("/api/processes",
                """
            {
              "code": "order.approve",
              "name": "Order Approval",
              "type": "BPMN",
              "tags": ["order", 42]
            }
            """);
    }

    @Test
    void rejectsNonStringProcessMetadata() throws Exception {
        mockMvc
            .perform(put("/api/processes/order.approve")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "name": 42
                    }
                    """))
            .andExpect(status().isBadRequest())
            .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST_BODY"))
            .andExpect(jsonPath("$.detail").value("The request body is invalid or malformed"));
        verifyNoServiceInteractions();
    }

    @Test
    void rejectsNonStringLogExportFilter() throws Exception {
        assertMalformed("/api/execution-logs/export", """
            {
              "processCode": 42
            }
            """);
    }

    @Test
    void rejectsPaginationFieldsOnLogExport() throws Exception {
        assertMalformed("/api/execution-logs/export", """
            {
              "page": 1
            }
            """);
    }

    @Test
    void rejectsNonStringLogPurgeCutoff() throws Exception {
        assertMalformed("/api/execution-logs/purge", """
            {
              "before": 42
            }
            """);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", " payment.approve", "payment.approve ", "invalid code", "payment/approve",
            "payment\u0000approve", "payment\uD800approve",
            "payment\uDC00approve",
            "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
            + "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"})
    void rejectsInvalidAsyncProcessCodeFiltersBeforeServiceAccess(String processCode) throws Exception {
        mockMvc
            .perform(get("/api/async-invocations").param("processCode", processCode))
            .andExpect(status().isBadRequest())
            .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        verifyNoServiceInteractions();
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"processCode\":\"payment.approve\"}", "{\"limit\":100}", "{\"invocations\":[]}",
            "{\"invocations\":[{\"invocationId\":\"inv-1\"}]}",
            "{\"invocations\":[{\"invocationId\":\"inv-1\",\"expectedRedriveCount\":-1}]}"})
    void rejectsInvalidDeadLetterSelectionBeforeAnyRequeue(String body) throws Exception {
        mockMvc
            .perform(post("/api/async-invocations/requeue-dead-letters")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(status().isBadRequest())
            .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON));
        verifyNoServiceInteractions();
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"expectedRedriveCount\":null}", "{\"expectedRedriveCount\":-1}",
            "{\"expectedRedriveCount\":2147483647}", "{\"expectedRedriveCount\":0,\"processCode\":\"other\"}"})
    void rejectsInvalidRedriveGenerationBeforeAnyRequeue(String body) throws Exception {
        mockMvc
            .perform(post("/api/async-invocations/inv-1/requeue")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(status().isBadRequest())
            .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON));
        verifyNoServiceInteractions();
    }

    @Test
    void acceptsAbsentAndExactAsyncProcessCodeFilters() throws Exception {
        mockMvc.perform(get("/api/async-invocations")).andExpect(status().isOk());
        verify(asyncInvocationService).list(null, null, 1, 20);
        mockMvc.perform(get("/api/async-invocations").param("processCode", "payment.approve")).andExpect(status()
            .isOk());
        verify(asyncInvocationService).list(null, "payment.approve", 1, 20);
    }

    static Stream<Arguments> invalidLogTextFilters() {
        return Stream
            .of("processCode", "keyword", "invocationId", "traceId", "namespace", "requestedVersion", "effectiveVersion",
                    "routingSource", "routeAlias", "status", "startTime", "endTime")
            .flatMap(field -> Stream
                .of("\u0000", "text\u0000value", "\uD800", "\uDC00")
                .map(value -> Arguments.of(field, value)));
    }

    @ParameterizedTest
    @MethodSource("invalidLogTextFilters")
    void rejectsInvalidUnicodeLogQueriesBeforeStorage(String field, String value) throws Exception {
        when(executionLogService.search(any(), eq(1), eq(20))).thenReturn(Page.empty());
        mockMvc
            .perform(get("/api/execution-logs").param(field, value))
            .andExpect(status().isBadRequest())
            .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        verifyNoServiceInteractions();
    }

    @ParameterizedTest
    @MethodSource("invalidLogTextFilters")
    void rejectsInvalidUnicodeLogExportsBeforeStorage(String field, String value) throws Exception {
        StringBuilder escaped = new StringBuilder();
        for (int index = 0; index < value.length(); index++) {
            escaped.append("\\u%04x".formatted((int) value.charAt(index)));
        }
        mockMvc
            .perform(post("/api/execution-logs/export")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"" + field + "\":\"" + escaped + "\"}"))
            .andExpect(status().isBadRequest())
            .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        verifyNoServiceInteractions();
    }

    @ParameterizedTest
    @ValueSource(strings = {"\u0000", "text\u0000value", "\uD800", "\uDC00"})
    void rejectsInvalidUnicodeMonitoringFiltersBeforeStorage(String value) throws Exception {
        mockMvc
            .perform(get("/api/monitoring/version-distribution").param("processCode", value))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        verifyNoServiceInteractions();
    }

    @ParameterizedTest
    @CsvSource({"metrics,timeRange,1h", "trends,timeRange,1h", "top-processes,timeRange,1h", "errors,timeRange,1h",
            "version-distribution,timeRange,1h", "trends,interval,1m"})
    void rejectsNullCharactersInMonitoringWindowsAndIntervals(String endpoint, String field, String value)
            throws Exception {
        when(executionLogService.aggregate(anyLong(), anyLong()))
            .thenReturn(new ExecutionLogService.ExecutionAggregate(0L, 0L, 0L, 0L));
        mockMvc
            .perform(get("/api/monitoring/" + endpoint).param(field, value + "\u0000"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        verifyNoServiceInteractions();
    }

    @ParameterizedTest
    @ValueSource(strings = {" 1h ", " \t "})
    void preservesTrimmedAndBlankMonitoringWindows(String timeRange) throws Exception {
        mockMvc
            .perform(get("/api/monitoring/trends").param("timeRange", timeRange).param("interval", " \t "))
            .andExpect(status().isOk());
    }

    @ParameterizedTest
    @ValueSource(strings = {"\u0000", "text\u0000value", "\uD800", "\uDC00"})
    void rejectsInvalidUnicodeDraftKeywordsBeforeStorage(String value) throws Exception {
        mockMvc
            .perform(get("/api/processes").param("keyword", value))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        verifyNoServiceInteractions();
    }

    @ParameterizedTest
    @ValueSource(strings = {"get", "update", "delete", "duplicate", "export"})
    void rejectsNullCharactersInDraftPathsBeforeStorage(String operation) throws Exception {
        String code = "draft\u0000code";
        String revision = "00000000-0000-4000-8000-000000000001";
        var request = switch (operation) {
            case "get" -> get("/api/processes/{code}", code);
            case "update" -> put("/api/processes/{code}", code)
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                        "{\"name\":\"Draft\",\"xml\":\"<bpm/>\",\"tags\":[],\"expectedRevision\":\"" + revision + "\"}");
            case "delete" -> delete("/api/processes/{code}", code).param("expectedRevision", revision);
            case "duplicate" -> post("/api/processes/{code}/duplicate", code)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"newCode\":\"draft.copy\",\"newName\":\"Copy\"}");
            case "export" -> get("/api/processes/{code}/export", code);
            default -> throw new AssertionError(operation);
        };
        mockMvc.perform(request).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code")
            .value("INVALID_REQUEST"));
        verifyNoServiceInteractions();
    }

    @Test
    void rejectsNullCharactersInLogPathsBeforeStorage() throws Exception {
        mockMvc
            .perform(get("/api/execution-logs/{id}", "log\u0000id"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        verifyNoServiceInteractions();
    }

    @Test
    void preservesUnicodeSearchTextAndAsciiTrimForLogQueries() throws Exception {
        when(executionLogService.search(any(), eq(1), eq(20))).thenReturn(Page.empty());
        mockMvc
            .perform(get("/api/execution-logs")
                .param("keyword", "  中文😀 %_!  ")
                .param("processCode", "  payment.approve  ")
                .param("traceId", " \t "))
            .andExpect(status().isOk());
        var query = ArgumentCaptor.forClass(ExecutionLogService.LogQuery.class);
        verify(executionLogService).search(query.capture(), eq(1), eq(20));
        assertThat(query.getValue().keyword()).isEqualTo("中文😀 %_!");
        assertThat(query.getValue().processCode()).isEqualTo("payment.approve");
        assertThat(query.getValue().traceId()).isNull();
    }

    @Test
    void preservesUnicodeSearchTextAndAsciiTrimForLogExports() throws Exception {
        String body = JsonMapper
            .builder()
            .build()
            .writeValueAsString(Map.of("keyword", "  中文😀 %_!  ", "processCode", "  payment.approve  ", "traceId",
                    " \t "));
        mockMvc
            .perform(post("/api/execution-logs/export").contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isOk());
        var query = ArgumentCaptor.forClass(ExecutionLogService.LogQuery.class);
        verify(executionLogService).export(query.capture());
        assertThat(query.getValue().keyword()).isEqualTo("中文😀 %_!");
        assertThat(query.getValue().processCode()).isEqualTo("payment.approve");
        assertThat(query.getValue().traceId()).isNull();
    }

    @ParameterizedTest
    @CsvSource({"/api/async-invocations,status,queued", "/api/processes,type,BPMN",
            "/api/processes,sortBy,updatedAt", "/api/processes,sortOrder,desc"})
    void rejectsNullCharactersBeforeNormalizingListSelectors(String path, String field, String value) throws Exception {
        mockMvc
            .perform(get(path).param(field, value + "\u0000"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        verifyNoServiceInteractions();
    }

    @ParameterizedTest
    @CsvSource({"execute,version,v1", "execute,alias,production",
            "async-invocations,version,v1", "async-invocations,alias,production"})
    void rejectsNullCharactersBeforeNormalizingExecutionRoutes(String operation, String field, String value)
            throws Exception {
        mockMvc
            .perform(post("/api/processes/payment.approve/" + operation)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"routing\":{\"" + field + "\":\"" + value + "\\u0000\"}}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        verifyNoServiceInteractions();
    }

    @Test
    void rejectsNullCharactersBeforeNormalizingPreviewIdentity() throws Exception {
        assertInvalidPreviewIdentity("code", "draft.payment\u0000");
    }

    @ParameterizedTest
    @ValueSource(strings = {"processCode", "version", "alias", "strategy", "notes", "targetingPolicy"})
    void rejectsNullCharactersBeforeNormalizingDeploymentFields(String field) throws Exception {
        var body = new LinkedHashMap<String, Object>(Map.of("processCode", "payment.approve", "version", "v1", "alias",
                "production", "strategy", "all_at_once", "expectedRouteRevision", "0"));
        body.put(field, body.getOrDefault(field, "text") + "\u0000");
        mockMvc
            .perform(post("/api/deployments")
                .header("Idempotency-Key", "unicode-request")
                .contentType(MediaType.APPLICATION_JSON)
                .content(JsonMapper.builder().build().writeValueAsString(body)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        verifyNoServiceInteractions();
    }

    @Test
    void rejectsNullCharactersBeforeNormalizingAnAbortReason() throws Exception {
        mockMvc
            .perform(post("/api/deployments/deploy-1/abort")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"expectedRevision\":\"1\",\"reason\":\"reason\\u0000\"}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        verifyNoServiceInteractions();
    }

    @Test
    void rejectsNullCharactersBeforeNormalizingPurgeCutoffs() throws Exception {
        mockMvc
            .perform(post("/api/execution-logs/purge")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"before\":\"2026-11-01T00:00:00Z\\u0000\"}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        verifyNoServiceInteractions();
    }

    @ParameterizedTest
    @ValueSource(strings = {"category", "tag"})
    void rejectsNullCharactersBeforeNormalizingExampleFilters(String field) throws Exception {
        mockMvc
            .perform(get("/api/examples/filter").param(field, "basic\u0000"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        verifyNoServiceInteractions();
    }

    @Test
    void rejectsNullCharactersBeforeNormalizingExampleIds() throws Exception {
        mockMvc
            .perform(get("/api/examples/{id}", "greeting\u0000"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        verifyNoServiceInteractions();
    }

    private void assertMalformed(String path, String body) throws Exception {
        mockMvc
            .perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isBadRequest())
            .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(jsonPath("$.type").value("urn:compileflow:problem:malformed-request-body"))
            .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST_BODY"))
            .andExpect(jsonPath("$.detail").value("The request body is invalid or malformed"));
        verifyNoServiceInteractions();
    }

    private void verifyNoServiceInteractions() {
        verifyNoInteractions(asyncInvocationService, canaryHealthService, routingOutboxAdminService, deploymentService,
                executionLogService, executionService, previewExecutionService, processDraftService, preflightService,
                processDeploymentService, exampleCatalogService);
    }
}
