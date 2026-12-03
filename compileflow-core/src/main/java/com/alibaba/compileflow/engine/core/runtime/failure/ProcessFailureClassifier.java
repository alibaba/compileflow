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
package com.alibaba.compileflow.engine.core.runtime.failure;

import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ErrorCode;
import com.alibaba.compileflow.engine.ProcessError;
import com.alibaba.compileflow.engine.ProcessExecutionException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeoutException;

/**
 * Classifies raw failures into stable {@link CompileFlowException} / {@link ProcessError} forms.
 *
 * @author yusu
 */
public final class ProcessFailureClassifier {
    private static final int MAX_CONTROLLED_MESSAGE_CODE_POINTS = 4_096;
    private static final String OMITTED_MESSAGE = " ... [truncated] ... ";

    private ProcessFailureClassifier() {
    }

    /**
     * Removes only asynchronous transport wrappers. A cyclic wrapper chain remains a failure
     * rather than trapping the caller or a completion thread while inspecting its causes.
     */
    public static Throwable unwrapAsyncFailure(Throwable failure) {
        Throwable cause = Objects.requireNonNull(failure, "failure");
        if (!(cause instanceof CompletionException || cause instanceof ExecutionException)) {
            return cause;
        }
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        while ((cause instanceof CompletionException || cause instanceof ExecutionException) && visited.add(cause)) {
            Throwable next = cause.getCause();
            if (next == null) {
                break;
            }
            cause = next;
        }
        return cause;
    }

    public static CompileFlowException classify(Exception exception) {
        Objects.requireNonNull(exception, "exception");
        if (exception instanceof CompileFlowException classified) {
            return classified;
        }
        if (exception instanceof ProcessExecutionException nestedFailure) {
            ErrorCode code;
            try {
                code = ErrorCode.fromCode(nestedFailure.getError().getCode());
            } catch (IllegalArgumentException unknownCode) {
                code = ErrorCode.CF_EXEC_001;
            }
            return new CompileFlowException(code, code.getMessage(), exception);
        }
        if (exception instanceof TimeoutException) {
            return new CompileFlowException(ErrorCode.CF_EXEC_004, ErrorCode.CF_EXEC_004.getMessage(), exception);
        }

        if (exception instanceof RejectedExecutionException) {
            return new CompileFlowException(ErrorCode.CF_EXEC_005, ErrorCode.CF_EXEC_005.getMessage(), exception);
        }

        if (exception instanceof InterruptedException) {
            Thread.currentThread().interrupt();
            return new CompileFlowException(ErrorCode.CF_EXEC_007, ErrorCode.CF_EXEC_007.getMessage(), exception);
        }

        if (exception instanceof CancellationException) {
            return new CompileFlowException(ErrorCode.CF_EXEC_007, ErrorCode.CF_EXEC_007.getMessage(), exception);
        }

        return new CompileFlowException(ErrorCode.CF_EXEC_001, ErrorCode.CF_EXEC_001.getMessage(), exception);
    }

    /**
     * Converts an internal diagnostic exception into a caller-safe process error.
     *
     * <p>Internal exception messages may contain compiler diagnostics, resource locations, or
     * plugin details. The public result and event contracts expose only the stable error code and
     * its controlled default description.
     *
     * @param failure classified internal failure
     * @return caller-safe process error
     */
    public static ProcessError toProcessError(CompileFlowException failure) {
        ErrorCode errorCode = Objects.requireNonNull(failure, "failure").getErrorCode();
        if (failure instanceof ProcessCallDepthException) {
            return new ProcessError(errorCode.getCode(), boundedControlledMessage(failure.getMessage()));
        }
        return new ProcessError(errorCode.getCode(), errorCode.getMessage());
    }

    private static String boundedControlledMessage(String message) {
        int codePoints = message.codePointCount(0, message.length());
        if (codePoints <= MAX_CONTROLLED_MESSAGE_CODE_POINTS) {
            return message;
        }
        int available = MAX_CONTROLLED_MESSAGE_CODE_POINTS - OMITTED_MESSAGE.codePointCount(0, OMITTED_MESSAGE.length());
        int prefix = available / 2;
        int suffix = available - prefix;
        return message.substring(0, message.offsetByCodePoints(0, prefix)) + OMITTED_MESSAGE
                + message.substring(message.offsetByCodePoints(0, codePoints - suffix));
    }
}
