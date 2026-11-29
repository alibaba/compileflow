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
package com.alibaba.compileflow.durable.api.run;

import com.alibaba.compileflow.durable.api.validation.DurableIdentifiers;
import com.alibaba.compileflow.engine.ProcessIdentifiers;
import com.alibaba.compileflow.engine.ProcessRef;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Closed, payload-bearing result of querying one Durable Process Run.
 *
 * <p>Terminal outcomes describe the Run's committed execution state. Under a bounded-drain stop
 * policy, a failed or cancelled Run may still have unresolved external Effects. Inspect
 * {@link ProcessRun#activeWork()} and {@link ProcessRun#termination()} through the engine's Run query
 * when external settlement matters; a terminal result alone does not prove it.</p>
 *
 * @author yusu
 */
public sealed interface ProcessRunResult {
    ProcessRunId runId();

    /**
     * Completed Run with its business output snapshot.
     *
     * <p>The output map is unmodifiable and preserves each declared business value type.
     * Results returned by the engine contain freshly decoded values owned by the caller;
     * modifying nested containers, arrays or application objects does not update the committed Run.</p>
     *
     * @param runId exact Run identity
     * @param namespace root Process namespace
     * @param processCode root Process code
     * @param processVersion exact Version selected at admission, or {@code null} when started from a definition
     * @param output typed business values in an unmodifiable outer map
     * @param completedAt authority completion time
     */
    record Succeeded(ProcessRunId runId, String namespace, String processCode, ProcessRef.Version processVersion,
            Map<String, Object> output, Instant completedAt) implements ProcessRunResult {
        public Succeeded {
            runId = Objects.requireNonNull(runId, "runId");
            namespace = ProcessIdentifiers.requireNamespace(namespace);
            processCode = ProcessIdentifiers.requireCode(processCode);
            requireSameProcess(namespace, processCode, processVersion);
            Objects.requireNonNull(output, "output");
            Map<String, Object> outputSnapshot = new LinkedHashMap<>();
            output.forEach((key, value) -> {
                String validated = DurableIdentifiers.requireIdentity(key, "output key", 256);
                if (outputSnapshot.containsKey(validated)) {
                    throw new IllegalArgumentException("output keys must be distinct under value equality");
                }
                outputSnapshot.put(validated, value);
            });
            output = Collections.unmodifiableMap(outputSnapshot);
            completedAt = Objects.requireNonNull(completedAt, "completedAt");
        }

        @Override
        public String toString() {
            return "Succeeded{runId=" + runId + ", processCode=" + processCode + ", outputKeys=" + output.keySet()
                    + ", completedAt=" + completedAt + '}';
        }
    }

    /**
     * Failed Run with bounded caller-safe failure information.
     *
     * @param runId exact Run identity
     * @param namespace root Process namespace
     * @param processCode root Process code
     * @param processVersion exact Version selected at admission, or {@code null} when started from a definition
     * @param errorCode stable failure code
     * @param errorMessage caller-safe failure message
     * @param completedAt authority completion time
     */
    record Failed(ProcessRunId runId, String namespace, String processCode, ProcessRef.Version processVersion,
            String errorCode, String errorMessage, Instant completedAt) implements ProcessRunResult {
        public Failed {
            runId = Objects.requireNonNull(runId, "runId");
            namespace = ProcessIdentifiers.requireNamespace(namespace);
            processCode = ProcessIdentifiers.requireCode(processCode);
            requireSameProcess(namespace, processCode, processVersion);
            errorCode = DurableIdentifiers.requireIdentity(errorCode, "errorCode", 128);
            errorMessage = DurableIdentifiers.requireHumanText(errorMessage, "errorMessage", 2_048);
            completedAt = Objects.requireNonNull(completedAt, "completedAt");
        }

        @Override
        public String toString() {
            return "Failed{runId=" + runId + ", processCode=" + processCode + ", errorCode=" + errorCode
                    + ", completedAt=" + completedAt + '}';
        }
    }

    /**
     * Run whose committed execution outcome is cancellation.
     *
     * @param runId exact Run identity
     * @param namespace root Process namespace
     * @param processCode root Process code
     * @param processVersion exact Version selected at admission, or {@code null} when started from a definition
     * @param completedAt authority completion time
     */
    record Cancelled(ProcessRunId runId, String namespace, String processCode, ProcessRef.Version processVersion,
            Instant completedAt) implements ProcessRunResult {
        public Cancelled {
            runId = Objects.requireNonNull(runId, "runId");
            namespace = ProcessIdentifiers.requireNamespace(namespace);
            processCode = ProcessIdentifiers.requireCode(processCode);
            requireSameProcess(namespace, processCode, processVersion);
            completedAt = Objects.requireNonNull(completedAt, "completedAt");
        }
    }

    /**
     * Existing Run that has not reached a terminal outcome.
     *
     * @param runId exact Run identity
     * @param namespace root Process namespace
     * @param processCode root Process code
     * @param processVersion exact Version selected at admission, or {@code null} when started from a definition
     * @param status current non-terminal status
     */
    record NotCompleted(ProcessRunId runId, String namespace, String processCode, ProcessRef.Version processVersion,
            ProcessRunStatus status) implements ProcessRunResult {
        public NotCompleted {
            runId = Objects.requireNonNull(runId, "runId");
            namespace = ProcessIdentifiers.requireNamespace(namespace);
            processCode = ProcessIdentifiers.requireCode(processCode);
            requireSameProcess(namespace, processCode, processVersion);
            status = Objects.requireNonNull(status, "status");
            if (status.isTerminal()) {
                throw new IllegalArgumentException("NotCompleted requires a non-terminal status");
            }
        }
    }

    /**
     * No Run is currently visible for the requested identity. Admission may still be in flight,
     * or retention may have hidden or deleted the Run; this is not proof that Start never committed.
     *
     * @param runId requested Run identity
     */
    record NotFound(ProcessRunId runId) implements ProcessRunResult {
        public NotFound {
            runId = Objects.requireNonNull(runId, "runId");
        }
    }

    private static void requireSameProcess(String namespace, String processCode, ProcessRef.Version processVersion) {
        if (processVersion != null
                && (!namespace.equals(processVersion.namespace()) || !processCode.equals(processVersion.code()))) {
            throw new IllegalArgumentException("processVersion must identify the same process");
        }
    }
}
