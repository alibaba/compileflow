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
package com.alibaba.compileflow.durable.spi.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.util.Collections;
import org.junit.jupiter.api.Test;

class EffectFailureDiagnosticTest {
    @Test
    void capturesOnlyCausalCodeMetadataAndKeepsCarriersRedacted() {
        var root = new IllegalArgumentException("private-password-query");
        root.setStackTrace(
                new StackTraceElement[] {new StackTraceElement("example.Admission", "admit", "secret-file", 42)});
        var wrapper = new IllegalStateException("private-business-payload", root);
        wrapper.addSuppressed(new RuntimeException("private-suppressed"));
        var value = EffectFailureDiagnostic.from(wrapper);
        assertThat(value.summary())
            .contains("java.lang.IllegalStateException", "java.lang.IllegalArgumentException",
                    "example.Admission.admit:42")
            .doesNotContain("private-", "secret-file");
        assertThat(value.toString()).doesNotContain("Admission", "private-", "IllegalArgumentException");
        assertThatThrownBy(() -> EffectFailureDiagnostic.from(null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void boundsCyclesLongFramesAndBrokenAccessorsWithoutChangingFatalSemantics() {
        Throwable chain = null;
        for (int i = 0; i < 20; i++) {
            var next = new RuntimeException("secret", chain);
            next.setStackTrace(Collections
                .nCopies(100, new StackTraceElement("类".repeat(300), "方法".repeat(300), "secret-file", 7))
                .toArray(StackTraceElement[]::new));
            chain = next;
        }
        assertThat(EffectFailureDiagnostic.from(chain).summary()).hasSizeLessThanOrEqualTo(4096).doesNotContain(
                "secret");
        var cycle = new RuntimeException("secret") {
            @Override
            public synchronized Throwable getCause() {
                return this;
            }
        };
        assertThat(EffectFailureDiagnostic.from(cycle).summary()).contains("cause cycle").doesNotContain("secret");
        var broken = new RuntimeException("secret") {
            @Override
            public StackTraceElement[] getStackTrace() {
                throw new IllegalStateException("private accessor");
            }
        };
        assertThat(EffectFailureDiagnostic.from(broken).summary())
            .contains("diagnostic unavailable")
            .doesNotContain("private accessor", "secret");
        var fatal = new OutOfMemoryError("fatal-secret");
        var vmFailure = new RuntimeException() {
            @Override
            public synchronized Throwable getCause() {
                throw fatal;
            }
        };
        assertThatThrownBy(() -> EffectFailureDiagnostic.from(vmFailure)).isSameAs(fatal);
    }
}
