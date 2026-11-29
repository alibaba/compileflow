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
package com.alibaba.compileflow.common.diagnostics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.util.Collections;
import org.junit.jupiter.api.Test;

class SafeFailureDiagnosticsTest {
    @Test
    void preservesRootTypeAndLocationWithoutPayloads() {
        IllegalArgumentException root = new IllegalArgumentException("secret-password");
        root.setStackTrace(
                new StackTraceElement[] {new StackTraceElement("app.Payment", "charge", "Secret.java", 42)});
        RuntimeException outer = new RuntimeException("private-input", root);
        outer.addSuppressed(new RuntimeException("secret-suppressed"));
        assertThat(SafeFailureDiagnostics.summarize(outer))
            .contains("java.lang.IllegalArgumentException", "app.Payment.charge:42")
            .doesNotContain("secret-password", "private-input", "secret-suppressed", "Secret.java");
    }

    @Test
    void removesControlAndDirectionCharactersFromStackLocations() {
        RuntimeException failure = new RuntimeException();
        failure.setStackTrace(
                new StackTraceElement[] {new StackTraceElement(("app." + (char) 0x202e + "Payment\u0001"),
                        ("charge\n" + (char) 0x200e), "file", 7)});
        assertThat(SafeFailureDiagnostics.summarize(failure))
            .contains("app._Payment_.charge__:7")
            .doesNotContain(("" + (char) 0x202e), "\u0001", "\n", ("" + (char) 0x200e));
    }

    @Test
    void boundsDeepCyclesAndLargeStackTraces() {
        RuntimeException first = new RuntimeException();
        RuntimeException second = new RuntimeException(first);
        first.initCause(second);
        assertThat(SafeFailureDiagnostics.summarize(first)).contains("cause cycle");
        Throwable chain = null;
        for (int i = 0; i < 100; i++) {
            RuntimeException next = new RuntimeException("secret", chain);
            StackTraceElement frame = new StackTraceElement("a".repeat(1000), "b".repeat(1000), "file", 1);
            next.setStackTrace(Collections.nCopies(100, frame).toArray(StackTraceElement[]::new));
            chain = next;
        }
        assertThat(SafeFailureDiagnostics.summarize(chain)).hasSizeLessThanOrEqualTo(4096).doesNotContain("secret");
    }

    @Test
    void brokenThrowableCannotReplaceTheOriginalFailure() {
        RuntimeException broken = new RuntimeException("secret") {
            @Override
            public StackTraceElement[] getStackTrace() {
                throw new IllegalStateException("private stack");
            }
        };
        assertThat(SafeFailureDiagnostics.summarize(broken))
            .contains("diagnostic unavailable")
            .doesNotContain("private stack", "secret");
    }

    @Test
    void brokenCauseAccessorCannotReplaceTheOriginalFailure() {
        RuntimeException broken = new RuntimeException("secret") {
            @Override
            public synchronized Throwable getCause() {
                throw new AssertionError("private assertion");
            }
        };
        assertThat(SafeFailureDiagnostics.summarize(broken))
            .contains("diagnostic unavailable")
            .doesNotContain("private assertion", "secret");
    }

    @Test
    void fatalVirtualMachineFailureStillPropagates() {
        OutOfMemoryError fatal = new OutOfMemoryError("fatal");
        RuntimeException broken = new RuntimeException() {
            @Override
            public StackTraceElement[] getStackTrace() {
                throw fatal;
            }
        };
        assertThatThrownBy(() -> SafeFailureDiagnostics.summarize(broken)).isSameAs(fatal);
    }
}
