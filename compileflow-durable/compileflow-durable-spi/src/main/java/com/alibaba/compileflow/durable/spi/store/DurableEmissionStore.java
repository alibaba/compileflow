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

import com.alibaba.compileflow.common.codec.Sha256;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.api.run.ProcessRunStatus;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * Required accepted-fact publication contract for every Durable Store provider.
 * Acknowledgements are retention hints, not Run execution authority.
 * Every provider closes publication at terminal status; earlier sealing is an explicit provider capability.
 */
public interface DurableEmissionStore {
    /**
     * Maximum total encoded payload bytes returned by one emission page.
     */
    int MAX_EMISSION_PAGE_BYTES = 4 * 1024 * 1024;

    /**
     * Reads a bounded page of the original Run's committed publication prefix. Providers apply
     * {@link #MAX_EMISSION_PAGE_BYTES} before transferring payloads into the client result set.
     *
     * @param runId original Run identity
     * @param afterSequence exclusive nonnegative sequence cursor
     * @param limit requested maximum item count, from one through 256
     * @return committed boundary metadata and ordered items within the page byte budget
     */
    EmissionPage listEmissions(ProcessRunId runId, long afterSequence, int limit);

    /**
     * Records a rebuildable retention hint only after the external projection transaction committed.
     *
     * @param runId original Run identity
     * @param finalSequence exact terminal publication boundary, including zero for an empty prefix
     * @return whether the retained terminal Run accepted this matching boundary
     */
    boolean acknowledgeEmissions(ProcessRunId runId, long finalSequence);

    /**
     * One opaque fact accepted by the original Run's fenced Turn transaction.
     *
     * @param sequence positive sequence within the Run publication
     * @param schema application-owned payload schema identifier
     * @param payload immutable encoded fact
     * @param digest SHA-256 digest of the exact encoded payload
     */
    record CommittedEmission(long sequence, String schema, DurableStore.Envelope payload, String digest) {
        public CommittedEmission {
            if (sequence < 1) {
                throw new IllegalArgumentException("Emission sequence must be positive");
            }
            Objects.requireNonNull(schema, "schema");
            Objects.requireNonNull(payload, "payload");
            if (!Sha256.hexDigest(payload.bytes()).equals(digest)) {
                throw new IllegalArgumentException("Emission payload digest mismatch");
            }
        }
    }

    /**
     * A committed publication prefix. A sealed prefix cannot grow even while its Run remains active.
     * The final sequence still proves native terminal status; only it may be acknowledged for retention.
     * A terminal-only provider may omit the seal time; an early seal must retain it.
     *
     * @param runId original Run identity
     * @param status native execution status observed with the publication boundary
     * @param lastSequence highest accepted sequence, or zero for an empty prefix
     * @param finalSequence immutable terminal boundary, or null while native execution is active
     * @param sealedSequence immutable closed prefix boundary, or null while publication remains open
     * @param sealedAt first database seal time, or null when absent or unavailable from a terminal-only provider
     * @param items immutable bounded page of committed facts
     */
    record EmissionPage(ProcessRunId runId, ProcessRunStatus status, long lastSequence, Long finalSequence,
            Long sealedSequence, Instant sealedAt, List<CommittedEmission> items) {
        /**
         * Constructs a page whose publication closes only when the Run becomes terminal.
         *
         * @param runId original Run identity
         * @param status native execution status observed with the boundary
         * @param lastSequence highest accepted sequence, or zero for an empty prefix
         * @param finalSequence terminal boundary, or null while execution and publication remain open
         * @param items bounded page of committed facts
         */
        public EmissionPage(ProcessRunId runId, ProcessRunStatus status, long lastSequence, Long finalSequence,
                List<CommittedEmission> items) {
            this(runId, status, lastSequence, finalSequence, finalSequence, null, items);
        }

        public EmissionPage {
            Objects.requireNonNull(runId, "runId");
            Objects.requireNonNull(status, "status");
            items = List.copyOf(items);
            if (lastSequence < 0 || status.isTerminal() != (finalSequence != null)
                    || finalSequence != null && finalSequence != lastSequence
                    || sealedSequence != null && (sealedSequence < 0 || sealedSequence != lastSequence)
                    || sealedSequence == null && sealedAt != null
                    || sealedSequence != null && sealedAt == null && finalSequence == null
                    || finalSequence != null && !finalSequence.equals(sealedSequence)) {
                throw new IllegalArgumentException("Invalid publication boundary");
            }
        }
    }
}
