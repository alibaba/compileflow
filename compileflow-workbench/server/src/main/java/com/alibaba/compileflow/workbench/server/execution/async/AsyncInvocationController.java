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
package com.alibaba.compileflow.workbench.server.execution.async;

import com.alibaba.compileflow.common.diagnostics.BestEffortLogging;
import com.alibaba.compileflow.deploy.api.error.DeploymentException;
import com.alibaba.compileflow.workbench.server.api.ApiProblemException;
import com.alibaba.compileflow.workbench.server.api.RedactedFailure;
import com.alibaba.compileflow.workbench.server.api.RequestValueParser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.Parameters;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.alibaba.compileflow.workbench.server.config.ConditionalOnWorkbenchExecution;
import com.alibaba.compileflow.workbench.server.config.WorkbenchExecutionProperties.Target;
import org.springframework.http.HttpStatus;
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
 * REST API for persisted whole-process invocations.
 *
 * @author yusu
 */
@RestController
@RequestMapping("/api")
@ConditionalOnWorkbenchExecution(Target.PROCESS)
public class AsyncInvocationController {
    private static final String DEFAULT_PAGE = "1";
    private static final String DEFAULT_PAGE_SIZE = "20";
    private static final String AFTER_ZERO = "0";
    private static final String MAX_PAGE_SIZE = "" + RequestValueParser.MAX_LIST_PAGE_SIZE;
    private static final Logger LOGGER = LoggerFactory.getLogger(AsyncInvocationController.class);
    private final AsyncInvocationService asyncInvocationService;

    public AsyncInvocationController(AsyncInvocationService asyncInvocationService) {
        this.asyncInvocationService = asyncInvocationService;
    }

    private static String normalizeStatus(String status) {
        String normalized = RequestValueParser.optionalTrimmedText(status, "status");
        if (normalized == null) {
            return null;
        }
        if (AsyncInvocationService.STATUS_QUEUED.equals(normalized)
                || AsyncInvocationService.STATUS_RUNNING.equals(normalized)
                || AsyncInvocationService.STATUS_SUCCEEDED.equals(normalized)
                || AsyncInvocationService.STATUS_DEAD_LETTER.equals(normalized)) {
            return normalized;
        }
        throw new IllegalArgumentException("status must be one of: queued, running, succeeded, dead_letter");
    }

    @PostMapping("/processes/{code}/async-invocations")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ResponseEntity<AsyncInvocationResponse> submitAsyncInvocation(@PathVariable String code,
            @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true) @RequestBody(required = false) AsyncInvocationSubmitRequest body) {
        try {
            return ResponseEntity.accepted().body(asyncInvocationService.submit(code, body));
        } catch (InvalidAsyncInvocationRequestException failure) {
            throw ApiProblemException.invalidRequest(failure.getMessage());
        } catch (AsyncInvocationService.AsyncInvocationConflictException failure) {
            throw ApiProblemException.conflict(failure.getMessage());
        } catch (DeploymentException failure) {
            throw failure;
        } catch (Exception failure) {
            BestEffortLogging.run(() -> LOGGER.error("Unexpected persisted async submission failure",
                    RedactedFailure.forLogging(failure)));
            throw ApiProblemException.internalError("Internal async invocation error");
        }
    }

    @GetMapping("/async-invocations")
    @Parameters({@Parameter(
            name = "page", in = ParameterIn.QUERY,
            schema = @Schema(implementation = Integer.class, defaultValue = DEFAULT_PAGE, minimum = "1")),
            @Parameter(
                    name = "pageSize", in = ParameterIn.QUERY,
                    schema = @Schema(
                            implementation = Integer.class, defaultValue = DEFAULT_PAGE_SIZE, minimum = "1",
                            maximum = MAX_PAGE_SIZE))})
    public ResponseEntity<AsyncInvocationListResponse> listAsyncInvocations(
            @Parameter(schema = @Schema(allowableValues = {"queued", "running", "succeeded", "dead_letter"})) @RequestParam(
                    required = false) String status,
            @Parameter(schema = @Schema(minLength = 1, maxLength = 128, pattern = "^[A-Za-z0-9][A-Za-z0-9._-]*$")) @RequestParam(
                    required = false) String processCode, @RequestParam(defaultValue = DEFAULT_PAGE) int page,
            @RequestParam(defaultValue = DEFAULT_PAGE_SIZE) int pageSize) {
        String normalizedStatus;
        String validatedProcessCode;
        try {
            normalizedStatus = normalizeStatus(status);
            validatedProcessCode = RequestValueParser.optionalProcessCode(processCode);
            RequestValueParser.requireOneBasedPage(page, pageSize, RequestValueParser.MAX_LIST_PAGE_SIZE);
        } catch (IllegalArgumentException failure) {
            throw ApiProblemException.invalidRequest(failure.getMessage());
        }
        return ResponseEntity.ok(asyncInvocationService.list(normalizedStatus, validatedProcessCode, page, pageSize));
    }

    @GetMapping("/monitoring/async-invocations")
    public ResponseEntity<AsyncInvocationHealthResponse> getAsyncInvocationHealth() {
        return ResponseEntity.ok(asyncInvocationService.health());
    }

    @GetMapping("/async-invocations/{invocationId}")
    public ResponseEntity<AsyncInvocationResponse> getAsyncInvocation(@PathVariable String invocationId) {
        String normalizedInvocationId;
        try {
            normalizedInvocationId = RequestValueParser.requiredInvocationId(invocationId);
        } catch (IllegalArgumentException failure) {
            throw ApiProblemException.invalidRequest(failure.getMessage());
        }
        AsyncInvocationResponse invocation = asyncInvocationService
            .get(normalizedInvocationId)
            .orElseThrow(() -> ApiProblemException.notFound(
                    "Async invocation '" + normalizedInvocationId + "' was not found"));
        return ResponseEntity.ok(invocation);
    }

    @GetMapping("/async-invocations/{invocationId}/attempts")
    @Parameters({@Parameter(
            name = "afterSequence", in = ParameterIn.QUERY,
            schema = @Schema(
                    type = "string", pattern = RequestValueParser.NON_NEGATIVE_DECIMAL_LONG_PATTERN, maxLength = 19,
                    defaultValue = AFTER_ZERO)),
            @Parameter(
                    name = "limit", in = ParameterIn.QUERY,
                    schema = @Schema(
                            implementation = Integer.class, defaultValue = DEFAULT_PAGE_SIZE, minimum = "1",
                            maximum = MAX_PAGE_SIZE))})
    public ResponseEntity<AsyncInvocationAttemptListResponse> listAsyncInvocationAttempts(
            @PathVariable String invocationId, @RequestParam(defaultValue = AFTER_ZERO) String afterSequence,
            @RequestParam(defaultValue = DEFAULT_PAGE_SIZE) int limit) {
        String normalizedInvocationId;
        long sequence;
        try {
            normalizedInvocationId = RequestValueParser.requiredInvocationId(invocationId);
            sequence = RequestValueParser.requiredDecimalLong(afterSequence, "afterSequence", 0L);
            RequestValueParser.requireLimit(limit, "limit", RequestValueParser.MAX_LIST_PAGE_SIZE);
        } catch (IllegalArgumentException failure) {
            throw ApiProblemException.invalidRequest(failure.getMessage());
        }
        return ResponseEntity.ok(asyncInvocationService
            .listAttempts(normalizedInvocationId, sequence, limit)
            .orElseThrow(() -> ApiProblemException.notFound(
                    "Async invocation '" + normalizedInvocationId + "' was not found")));
    }

    @PostMapping("/async-invocations/{invocationId}/requeue")
    public ResponseEntity<AsyncInvocationResponse> requeueAsyncInvocation(@PathVariable String invocationId,
            @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true) @RequestBody(required = false) AsyncInvocationRequeueRequest body) {
        String normalizedInvocationId;
        try {
            normalizedInvocationId = RequestValueParser.requiredInvocationId(invocationId);
        } catch (IllegalArgumentException failure) {
            throw ApiProblemException.invalidRequest(failure.getMessage());
        }
        if (body == null) {
            throw ApiProblemException.invalidRequest("Requeue request body is required");
        }
        Optional<AsyncInvocationResponse> invocation;
        try {
            invocation = asyncInvocationService.requeue(normalizedInvocationId, body.expectedRedriveCount());
        } catch (AsyncInvocationService.AsyncInvocationConflictException failure) {
            throw ApiProblemException.conflict(failure.getMessage());
        } catch (Exception failure) {
            BestEffortLogging.run(() -> LOGGER.error("Unexpected persisted async requeue failure",
                    RedactedFailure.forLogging(failure)));
            throw ApiProblemException.internalError("Internal async invocation error");
        }
        return ResponseEntity.ok(invocation.orElseThrow(() -> ApiProblemException.notFound(
                "Async invocation '" + normalizedInvocationId + "' was not found")));
    }

    @PostMapping("/async-invocations/requeue-dead-letters")
    @Operation(requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true))
    public ResponseEntity<AsyncInvocationDeadLetterRequeueResponse> requeueAsyncInvocationDeadLetters(
            @RequestBody(required = false) AsyncInvocationDeadLetterRequeueRequest body) {
        if (body == null) {
            throw ApiProblemException.invalidRequest("Requeue request body is required");
        }
        return ResponseEntity.ok(asyncInvocationService.requeueDeadLetters(body));
    }
}
