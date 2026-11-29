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

import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.common.diagnostics.BestEffortLogging;
import com.alibaba.compileflow.common.diagnostics.SafeFailureDiagnostics;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Payload-free internal diagnostics, bounded independently of Run retry rate.
 */
final class DurableTurnFaultDiagnostics {
    private static final long INTERVAL_NANOS = TimeUnit.SECONDS.toNanos(30);
    private final Logger logger;
    private final LongSupplier clock;
    private boolean logged;
    private long lastLogNanos;
    private long suppressed;

    DurableTurnFaultDiagnostics() {
        this(LoggerFactory.getLogger(DurableTurnWorker.class), System::nanoTime);
    }

    DurableTurnFaultDiagnostics(Logger logger, LongSupplier clock) {
        this.logger = logger;
        this.clock = clock;
    }

    void record(ProcessRunId runId, UUID processId, String phase, Throwable fault) {
        record("fault", runId, processId, phase, fault);
    }

    void recordUnavailable(ProcessRunId runId, UUID processId, String phase, Throwable failure) {
        record("runtime not ready", runId, processId, phase, failure);
    }

    private void record(String reason, ProcessRunId runId, UUID processId, String phase, Throwable failure) {
        long skipped = admit();
        if (skipped >= 0L) {
            BestEffortLogging.run(() -> logger.warn("Durable turn {}: runId={}, processId={}, phase={}, suppressedSinceLastDiagnostic={}, "
                    + "failure={}", reason, runId, processId, phase, skipped, SafeFailureDiagnostics.summarize(failure)));
        }
    }

    // No Run-indexed map: the number of Runs and failures cannot grow diagnostic state.
    private synchronized long admit() {
        long now = clock.getAsLong();
        if (logged && now - lastLogNanos < INTERVAL_NANOS) {
            if (suppressed < Long.MAX_VALUE) {
                suppressed++;
            }
            return -1L;
        }
        logged = true;
        lastLogNanos = now;
        long skipped = suppressed;
        suppressed = 0L;
        return skipped;
    }
}
