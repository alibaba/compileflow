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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.handler;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.turbo.TurboFilter;
import ch.qos.logback.core.spi.FilterReply;
import com.alibaba.compileflow.deploy.api.ProcessDeploymentService;
import com.alibaba.compileflow.deploy.api.error.DeploymentErrorCode;
import com.alibaba.compileflow.deploy.api.error.DeploymentException;
import com.alibaba.compileflow.durable.api.DurableOperatorService;
import com.alibaba.compileflow.durable.api.DurableProcessEngine;
import com.alibaba.compileflow.durable.api.error.DurableErrorCode;
import com.alibaba.compileflow.durable.api.error.DurableProcessException;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.runtime.DurableJsonCommands;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.workbench.server.api.ApiProblems;
import com.alibaba.compileflow.workbench.server.config.CompileFlowWorkbenchServerProperties;
import com.alibaba.compileflow.workbench.server.config.ServerJacksonConfiguration;
import com.alibaba.compileflow.workbench.server.config.WorkbenchExecutionProperties;
import com.alibaba.compileflow.workbench.server.deployment.DeploymentExceptionHandler;
import com.alibaba.compileflow.workbench.server.durable.DurableApiExceptionHandler;
import com.alibaba.compileflow.workbench.server.durable.DurableRequestLimits;
import com.alibaba.compileflow.workbench.server.durable.DurableRequestMetadataReader;
import com.alibaba.compileflow.workbench.server.durable.DurableRunController;
import com.alibaba.compileflow.workbench.server.monitoring.ExecutionLogExceptionHandler;
import com.alibaba.compileflow.workbench.server.monitoring.ExecutionLogQueryLimitExceededException;
import com.alibaba.compileflow.workbench.server.process.ProcessController;
import com.alibaba.compileflow.workbench.server.process.ProcessDefinitionPreflightService;
import com.alibaba.compileflow.workbench.server.process.ProcessDraftExceptionHandler;
import com.alibaba.compileflow.workbench.server.process.ProcessDraftService;
import com.alibaba.compileflow.workbench.server.security.ApiKeyAuthFilter;
import com.alibaba.compileflow.workbench.server.security.ServerIdentity;
import jakarta.servlet.Filter;
import jakarta.servlet.ServletException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.slf4j.Marker;
import org.springframework.boot.actuate.autoconfigure.endpoint.web.WebEndpointProperties;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.ByteArrayHttpMessageConverter;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.http.converter.json.ProblemDetailJacksonMixin;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.mock.http.MockHttpInputMessage;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.util.unit.DataSize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.async.AsyncRequestTimeoutException;
import tools.jackson.databind.json.JsonMapper;

class ApiExceptionHandlerContractTest {
    private static final String PROCESS_PATH = "/api/processes/flow";
    private static final String RUN_ID = "123e4567-e89b-42d3-a456-426614174000";
    private static final String RUN_PATH = "/api/durable/runs/" + RUN_ID;
    private ProcessDraftService drafts;
    private DurableProcessEngine engine;
    private DurableRequestLimits limits;
    private ProcessController processController;
    private DurableRunController durableController;
    private CompileFlowWorkbenchServerProperties server;
    private JsonMapper mapper;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        drafts = mock(ProcessDraftService.class);
        engine = mock(DurableProcessEngine.class);
        when(engine.operator()).thenReturn(mock(DurableOperatorService.class));
        var policy = new WorkbenchExecutionProperties(WorkbenchExecutionProperties.Target.DURABLE,
                WorkbenchExecutionProperties.Environment.PRODUCTION, true, false, false, 1, 1, 1, 1);
        limits = new DurableRequestLimits(policy);
        server = mock(CompileFlowWorkbenchServerProperties.class);
        when(server.getPreviewExecution()).thenReturn(new CompileFlowWorkbenchServerProperties.PreviewExecution(false));
        when(server.getHttp()).thenReturn(new CompileFlowWorkbenchServerProperties.Http(DataSize.ofBytes(16)));
        var identity = mock(ServerIdentity.class);
        when(identity.principal()).thenReturn("contract-test");
        processController = new ProcessController(null, mock(ProcessDefinitionPreflightService.class), drafts,
                mock(ProcessDeploymentService.class), identity);
        durableController = new DurableRunController(engine, mock(DurableJsonCommands.class),
                mock(DurableRequestMetadataReader.class), policy, limits, identity, server);
        var builder = JsonMapper.builder();
        new ServerJacksonConfiguration().strictJsonMapperBuilderCustomizer().customize(builder);
        mapper = builder.addMixIn(ProblemDetail.class, ProblemDetailJacksonMixin.class).build();
        mvc = http();
    }

    @ParameterizedTest
    @ValueSource(strings = {PROCESS_PATH, "/%61pi/processes/flow"})
    void unexpectedControllerDependencyFailureUsesRedactedProblem(String path) throws Exception {
        when(drafts.getProcess("flow"))
            .thenThrow(new IllegalStateException("secret-payload", new IllegalArgumentException("secret-cause")));

        var response = problem(mvc.perform(get(URI.create(path))), 500, "INTERNAL_ERROR", path)
            .andExpect(handler().handlerType(ProcessController.class))
            .andExpect(handler().methodName("getProcess"))
            .andExpect(jsonPath("$.title").value("Internal server error"))
            .andExpect(jsonPath("$.detail").value("An unexpected server error occurred"))
            .andExpect(jsonPath("$.exception").doesNotExist())
            .andExpect(jsonPath("$.trace").doesNotExist())
            .andReturn()
            .getResponse();

        assertThat(response.getContentAsString(StandardCharsets.UTF_8))
            .doesNotContain("secret-payload", "secret-cause", "IllegalStateException", "IllegalArgumentException");
        verify(drafts).getProcess("flow");
    }

    @Test
    void loggingFailureCannotReplaceTheRedactedProblem() throws Exception {
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        TurboFilter brokenLogger = new TurboFilter() {
            @Override
            public FilterReply decide(Marker marker, Logger logger, Level level, String format, Object[] arguments,
                    Throwable failure) {
                if (logger.getName().equals(ApiExceptionHandler.class.getName())) {
                    throw new IllegalStateException("diagnostic backend unavailable");
                }
                return FilterReply.NEUTRAL;
            }
        };
        brokenLogger.start();
        context.addTurboFilter(brokenLogger);
        try {
            when(drafts.getProcess("flow")).thenThrow(new IllegalStateException("secret-payload"));
            var response = problem(mvc.perform(get(PROCESS_PATH)), 500, "INTERNAL_ERROR", PROCESS_PATH)
                .andExpect(jsonPath("$.detail").value("An unexpected server error occurred"))
                .andReturn()
                .getResponse();
            assertThat(response.getContentAsString(StandardCharsets.UTF_8))
                .doesNotContain("secret-payload", "diagnostic backend unavailable");
        } finally {
            context.getTurboFilterList().remove(brokenLogger);
            brokenLogger.stop();
        }
    }

    @Test
    @Timeout(value = 5, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void cyclicCauseChainRemainsMalformedRequest() {
        RuntimeException first = new RuntimeException("first");
        RuntimeException second = new RuntimeException("second", first);
        first.initCause(second);
        var failure = new HttpMessageNotReadableException("malformed", first, new MockHttpInputMessage(new byte[0]));
        var request = new ServletWebRequest(new MockHttpServletRequest());

        var response = new ApiExceptionHandler()
            .handleHttpMessageNotReadable(failure, new HttpHeaders(), HttpStatus.BAD_REQUEST, request);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody())
            .isInstanceOfSatisfying(ProblemDetail.class, problem -> assertThat(problem.getProperties())
                .containsEntry("code", "MALFORMED_REQUEST_BODY"));
    }

    @Test
    void standardMvcValidationRemainsBadRequest() throws Exception {
        problem(mvc.perform(get("/api/processes").param("page", "not-an-integer")), 400, "INVALID_REQUEST",
                "/api/processes");
        verifyNoInteractions(drafts);
    }

    @Test
    void expectedMissingResourceRemainsNotFound() throws Exception {
        when(drafts.getProcess("flow")).thenReturn(Optional.empty());
        problem(mvc.perform(get(PROCESS_PATH)), 404, "RESOURCE_NOT_FOUND", PROCESS_PATH);
    }

    @Test
    void missingApiKeyUsesProblemBeforeControllerInvocation() throws Exception {
        var authentication = mock(CompileFlowWorkbenchServerProperties.Authentication.class);
        when(authentication.getMode()).thenReturn(CompileFlowWorkbenchServerProperties.AuthenticationMode.API_KEY);
        when(authentication.getApiKey()).thenReturn("test-api-key");
        when(server.getAuthentication()).thenReturn(authentication);
        var filter = new ApiKeyAuthFilter(server, new WebEndpointProperties(), mapper);

        problem(http(filter).perform(get(PROCESS_PATH)), 401, "UNAUTHENTICATED", PROCESS_PATH)
            .andExpect(jsonPath("$.detail").value("Invalid or missing API key"));
        verifyNoInteractions(drafts);
    }

    @Test
    void disabledDurableCapabilityRemainsForbidden() throws Exception {
        problem(mvc.perform(get(RUN_PATH + "/result")), 403, "DURABLE_OPERATION_DISABLED", RUN_PATH + "/result");
        verify(engine, never()).getRun(any());
    }

    @Test
    void exhaustedDurableBudgetRemainsTooManyRequests() {
        limits.query(() -> {
            try {
                problem(mvc.perform(get(RUN_PATH)), 429, "DURABLE_CAPACITY_EXHAUSTED", RUN_PATH);
            } catch (Exception failure) {
                throw new AssertionError(failure);
            }
            return null;
        });
        verify(engine, never()).getRun(any());
    }

    @Test
    void bodyLimitRemainsAProblemEmittedBeforeMvc() throws Exception {
        problem(http(new RequestBodySizeFilter(server, mapper))
                    .perform(post("/api/processes").contentType(MediaType.APPLICATION_JSON).content(" ".repeat(17))),
                413, "PAYLOAD_TOO_LARGE", "/api/processes");
        verifyNoInteractions(drafts);
    }

    @Test
    void unsupportedMediaTypeRetainsItsFrameworkStatus() throws Exception {
        problem(mvc.perform(post("/api/processes").contentType(MediaType.TEXT_PLAIN).content("plain")), 415,
                "UNSUPPORTED_MEDIA_TYPE", "/api/processes");
        verifyNoInteractions(drafts);
    }

    @Test
    void frameworkProblemMayOmitDetailWithoutBecomingAnInternalError() throws Exception {
        when(drafts.getProcess("flow")).thenThrow(new AsyncRequestTimeoutException());
        problem(mvc.perform(get(PROCESS_PATH)), 503, "SERVICE_UNAVAILABLE", PROCESS_PATH)
            .andExpect(jsonPath("$.detail").doesNotExist());
    }

    @ParameterizedTest
    @CsvSource({"INVALID_ARGUMENT,400", "RUN_NOT_FOUND,404", "CONCURRENT_MODIFICATION,409", "UNSUPPORTED_PROCESS,422",
            "INTERNAL_ERROR,500", "STORE_UNAVAILABLE,503"})
    void durableDomainHandlerPrecedesGenericFallback(DurableErrorCode code, int expectedStatus) throws Exception {
        when(engine.getRun(new ProcessRunId(RUN_ID))).thenThrow(DurableProcessException.of(code, "secret-domain-message"));
        var response = problem(mvc.perform(get(RUN_PATH)), expectedStatus, "DURABLE_" + code.name(), RUN_PATH)
            .andExpect(jsonPath("$.title").value("Durable operation failed"))
            .andReturn()
            .getResponse();
        assertThat(response.getContentAsString(StandardCharsets.UTF_8)).doesNotContain("secret-domain-message");
    }

    @Test
    void deploymentDomainHandlerPrecedesGenericFallback() throws Exception {
        when(drafts.getProcess("flow"))
            .thenThrow(DeploymentException.fromRef(DeploymentErrorCode.CONCURRENT_MODIFICATION, "secret-deploy-message",
                    ProcessRef.version(ProcessRef.DEFAULT_NAMESPACE, "flow", "v1")));
        var response = problem(mvc.perform(get(PROCESS_PATH)), 409, "CONCURRENT_MODIFICATION", PROCESS_PATH)
            .andExpect(jsonPath("$.title").value("Deployment request failed"))
            .andReturn()
            .getResponse();
        assertThat(response.getContentAsString(StandardCharsets.UTF_8)).doesNotContain("secret-deploy-message");
    }

    @Test
    void draftDomainHandlerPrecedesGenericFallback() throws Exception {
        when(drafts.getProcess("flow"))
            .thenThrow(new ObjectOptimisticLockingFailureException(ProcessDraftService.class, "record-id"));
        problem(mvc.perform(get(PROCESS_PATH)), 409, "PROCESS_REVISION_CONFLICT", PROCESS_PATH);
    }

    @Test
    void logQueryDomainHandlerPrecedesGenericFallbackAndPreservesExtensions() throws Exception {
        when(drafts.getProcess("flow")).thenThrow(new ExecutionLogQueryLimitExceededException(25));
        problem(mvc.perform(get(PROCESS_PATH)), 422, "EXECUTION_LOG_QUERY_LIMIT_EXCEEDED", PROCESS_PATH)
            .andExpect(jsonPath("$.maxRows").value(25));
    }

    @Test
    void problemInstanceRetainsTheRawPathWithoutQueryParameters() throws Exception {
        when(drafts.getProcess("flow")).thenThrow(new IllegalStateException("unavailable"));
        problem(mvc.perform(get(URI.create("/%61pi/processes/flow?view=summary"))), 500, "INTERNAL_ERROR",
                "/%61pi/processes/flow");
    }

    @Test
    void preservesAnExplicitProblemInstance() throws Exception {
        problem(mvc.perform(get("/api/problem-instance")), 400, "INVALID_REQUEST", "urn:compileflow:test:occurrence");
    }

    @Test
    void successfulResponseBodiesRemainUnchanged() throws Exception {
        mvc
            .perform(get("/api/success-probe"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("ready"))
            .andExpect(jsonPath("$.instance").doesNotExist());
    }

    @Test
    void nonApiControllerFailureRemainsOutsideTheFallback() {
        assertThatThrownBy(() -> mvc.perform(get("/non-api-probe")))
            .isInstanceOf(ServletException.class)
            .hasRootCauseInstanceOf(IllegalStateException.class)
            .hasRootCauseMessage("outside-api");
    }

    private MockMvc http(Filter... filters) {
        // Register the catch-all first so the tests require explicit domain-advice priority.
        return MockMvcBuilders
            .standaloneSetup(processController, durableController, new NonApiController(),
                    new ProblemResponseController())
            .setControllerAdvice(new ApiExceptionHandler(), new DeploymentExceptionHandler(),
                    new DurableApiExceptionHandler(), new ExecutionLogExceptionHandler(),
                    new ProcessDraftExceptionHandler())
            .setMessageConverters(new ByteArrayHttpMessageConverter(), new JacksonJsonHttpMessageConverter(mapper))
            .addFilters(filters)
            .build();
    }

    private static ResultActions problem(ResultActions response, int expectedStatus, String code, String instance)
            throws Exception {
        return response
            .andExpect(status().is(expectedStatus))
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(jsonPath("$.type")
                .value("urn:compileflow:problem:" + code.toLowerCase(Locale.ROOT).replace('_', '-')))
            .andExpect(jsonPath("$.status").value(expectedStatus))
            .andExpect(jsonPath("$.code").value(code))
            .andExpect(jsonPath("$.instance").value(instance));
    }

    @RestController
    static final class ProblemResponseController {
        @GetMapping("/api/problem-instance")
        ProblemDetail problem() {
            ProblemDetail problem = ApiProblems.create(HttpStatus.BAD_REQUEST, ApiProblems.INVALID_REQUEST,
                    "Invalid request", "The test request is invalid");
            problem.setInstance(URI.create("urn:compileflow:test:occurrence"));
            return problem;
        }

        @GetMapping("/api/success-probe")
        Map<String, String> success() {
            return Map.of("status", "ready");
        }
    }

    @RestController
    static final class NonApiController {
        @GetMapping("/non-api-probe")
        String fail() {
            throw new IllegalStateException("outside-api");
        }
    }
}
