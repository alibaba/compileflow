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

import com.alibaba.compileflow.durable.api.error.DurableErrorCode;
import com.alibaba.compileflow.durable.api.error.DurableProcessException;
import com.alibaba.compileflow.durable.api.validation.DurableScheduleTime;
import com.alibaba.compileflow.workbench.server.api.ApiProblems;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Domain failures stay typed; diagnostic causes and business payloads never enter HTTP errors.
 */
@Order(0)
@RestControllerAdvice(assignableTypes = DurableRunController.class)
public final class DurableApiExceptionHandler {
    @ExceptionHandler(DurableProcessException.class)
    public ProblemDetail durable(DurableProcessException failure) {
        HttpStatus status = switch (failure.getErrorCode()) {
            case RUN_NOT_FOUND, VERSION_NOT_FOUND, PROCESS_NOT_FOUND, EFFECT_NOT_FOUND, OUTBOX_EVENT_NOT_FOUND -> HttpStatus.NOT_FOUND;
            case RUN_ALREADY_EXISTS, WAIT_COMPLETION_MISMATCH, RUN_CONTROL_NOT_ALLOWED, CONCURRENT_MODIFICATION -> HttpStatus.CONFLICT;
            case INVALID_ARGUMENT, INVALID_WAIT_TOKEN -> HttpStatus.BAD_REQUEST;
            case UNSUPPORTED_PROCESS, PROCESS_IDENTITY_MISMATCH, ARTIFACT_DIGEST_MISMATCH -> HttpStatus.UNPROCESSABLE_CONTENT;
            case STORE_UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE;
            case INTERNAL_ERROR -> HttpStatus.INTERNAL_SERVER_ERROR;
        };
        return ApiProblems.create(status, "DURABLE_" + failure.getErrorCode().name(), "Durable operation failed",
                detailFor(failure));
    }

    private static String detailFor(DurableProcessException failure) {
        if (failure.getErrorCode() == DurableErrorCode.UNSUPPORTED_PROCESS
                && "DURABLE_TIME_INVALID".equals(failure.getContext().get("problemCode"))) {
            return "Use deadlineAt and wakeAt values in [" + DurableScheduleTime.MINIMUM + ", "
                    + DurableScheduleTime.MAXIMUM + "]. Wait deadlineAt values must use whole-millisecond precision."
                    + " Relative delays must be nonnegative whole-millisecond durations no greater than "
                    + DurableScheduleTime.MAX_DELAY + ".";
        }
        return "The operation failed with " + failure.getErrorCode().name()
                + ". After an ambiguous start response, query the same Run ID before taking further action.";
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ProblemDetail invalid(IllegalArgumentException failure) {
        return ApiProblems.create(HttpStatus.BAD_REQUEST, ApiProblems.INVALID_REQUEST, "Invalid Durable request",
                "Invalid identity, selector, cursor, payload, or operation revision");
    }
}
