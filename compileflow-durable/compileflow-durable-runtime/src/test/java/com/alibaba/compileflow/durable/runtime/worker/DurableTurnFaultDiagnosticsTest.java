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
package com.alibaba.compileflow.durable.runtime.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;

class DurableTurnFaultDiagnosticsTest {
    @Test
    void correlatesSafeRootCauseAndBoundsRepeatedFaultsWithoutRunIndexedState() {
        Logger logger = mock(Logger.class);
        AtomicLong clock = new AtomicLong();
        DurableTurnFaultDiagnostics diagnostics = new DurableTurnFaultDiagnostics(logger, clock::get);
        ProcessRunId run = new ProcessRunId(UUID.randomUUID().toString());
        UUID process = UUID.randomUUID();
        IllegalArgumentException root = new IllegalArgumentException("private-continuation-payload");
        root.setStackTrace(
                new StackTraceElement[] {new StackTraceElement("example.Decoder", "decode", "secret-file", 42)});
        RuntimeException wrapper = new IllegalStateException("private-run-state", root);

        diagnostics.record(run, process, "decode-continuation", wrapper);
        for (int i = 0; i < 100; i++) {
            diagnostics.record(new ProcessRunId(UUID.randomUUID().toString()), process, "execute-turn", wrapper);
        }
        assertThat(mockingDetails(logger).getInvocations()).hasSize(1);
        Object[] first = mockingDetails(logger).getInvocations().iterator().next().getArguments();
        assertThat(first).contains(run, process, "decode-continuation", 0L);
        String summary = (String) first[first.length - 1];
        assertThat(summary)
            .contains("java.lang.IllegalArgumentException", "example.Decoder", "decode", "42")
            .doesNotContain("private-continuation-payload", "private-run-state", "secret-file");
        assertThat(summary.length()).isLessThanOrEqualTo(4096);
        assertThat(first).noneMatch(Throwable.class::isInstance);

        clock.addAndGet(TimeUnit.SECONDS.toNanos(30));
        diagnostics.recordUnavailable(run, process, "load-process", wrapper);
        assertThat(mockingDetails(logger).getInvocations()).hasSize(2);
        Object[] second =
                mockingDetails(logger).getInvocations().stream().skip(1).findFirst().orElseThrow().getArguments();
        assertThat(second).contains("runtime not ready", run, process, "load-process", 100L);
        assertThat((String) second[second.length - 1])
            .doesNotContain("private-continuation-payload", "private-run-state", "secret-file");
        assertThat(second).noneMatch(Throwable.class::isInstance);
    }
}
