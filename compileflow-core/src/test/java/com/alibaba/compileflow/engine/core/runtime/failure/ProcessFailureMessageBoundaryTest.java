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

import static org.assertj.core.api.Assertions.assertThat;
import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ErrorCode;
import com.alibaba.compileflow.engine.ProcessError;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeoutException;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class ProcessFailureMessageBoundaryTest {
    @AfterEach
    void clearInterruptFlag() {
        Thread.interrupted();
    }

    @Test
    void boundsControlledDepthDiagnosticsAndPreservesTheCompleteInternalFailure() {
        List<String> path = IntStream.range(0, 33).mapToObj(index -> {
            String prefix = "flow" + index + "_";
            return prefix + "x".repeat(128 - prefix.length());
        }).toList();
        ProcessCallDepthException failure = new ProcessCallDepthException(path, 32);
        String completeMessage = failure.getMessage();
        assertThat(completeMessage.codePointCount(0, completeMessage.length())).isGreaterThan(4_096);

        ProcessError error = ProcessFailureClassifier.toProcessError(failure);

        assertThat(error.getCode()).isEqualTo(ErrorCode.CF_EXEC_013.getCode());
        assertThat(error.getMessage())
            .startsWith("Process call depth 33 exceeds configured maximum 32:")
            .contains(path.get(0), path.get(32), "[truncated]");
        assertThat(error.getMessage().codePointCount(0, error.getMessage().length())).isLessThanOrEqualTo(4_096);
        assertThat(failure.getMessage()).isEqualTo(completeMessage);
        assertThat(failure.getProcessCallPath()).containsExactlyElementsOf(path);
    }

    @Test
    void everyClassifiedCodeUsesItsDefaultDescriptionInsteadOfUnboundedPrivateDiagnostics() {
        String privateMessage = "credential=must-not-escape; ".repeat(1_000);
        for (ErrorCode code : ErrorCode.values()) {
            CompileFlowException failure = new CompileFlowException(code, privateMessage);
            ProcessError error = ProcessFailureClassifier.toProcessError(ProcessFailureClassifier.classify(failure));

            assertThat(error.getCode()).isEqualTo(code.getCode());
            assertThat(error.getMessage()).isEqualTo(code.getMessage()).doesNotContain("must-not-escape");
            assertThat(failure.getMessage()).isEqualTo(privateMessage);
        }
    }

    @Test
    void rawInfrastructureAndApplicationFailuresRemainClassifiedWithoutEchoingLongMessages() {
        String privateMessage = "private-source-and-input-".repeat(1_000);
        List<Exception> failures = List.of(new Exception(privateMessage), new TimeoutException(privateMessage),
                new RejectedExecutionException(privateMessage), new CancellationException(privateMessage),
                new InterruptedException(privateMessage));
        List<ErrorCode> codes = List.of(ErrorCode.CF_EXEC_001, ErrorCode.CF_EXEC_004, ErrorCode.CF_EXEC_005,
                ErrorCode.CF_EXEC_007, ErrorCode.CF_EXEC_007);
        for (int index = 0; index < failures.size(); index++) {
            ProcessError error =
                    ProcessFailureClassifier.toProcessError(ProcessFailureClassifier.classify(failures.get(index)));

            assertThat(error.getCode()).isEqualTo(codes.get(index).getCode());
            assertThat(error.getMessage()).isEqualTo(codes.get(index).getMessage());
        }
    }
}
