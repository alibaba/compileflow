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
package com.alibaba.compileflow.durable.spi.emission;

import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.common.extension.Extension;
import com.alibaba.compileflow.common.extension.ExtensionContext;
import com.alibaba.compileflow.common.extension.ExtensionPoint;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Host application extension for domain fact extraction from exact old and candidate root snapshots.
 * Runs outside the Store transaction. It may read immutable referenced material, but must
 * not dispatch business work or mutate domain state. A lost lease discards all candidates.
 * Returned facts describe newly accepted observations, never mere external completion.
 *
 * <p>On successful root completion, the candidate list contains the final root state, including
 * non-return variables; {@code terminalOutput} contains only declared return values. On terminal
 * process failure, both root lists contain the last committed snapshots, without transient
 * failed-turn changes.</p>
 *
 * @author yusu
 */
@FunctionalInterface
public interface DurableTurnEmissionSource extends Extension<ExtensionContext> {
    String EXT_CODE = "com.alibaba.compileflow.durable.spi.emission.DurableTurnEmissionSource.deriveEmissions";

    /**
     * Derives candidate facts for one Turn; only its accepted commit may publish them.
     * The runtime may repeat extraction after a rejected commit or a recoverable failure.
     *
     * @param runId original Run identity
     * @param processId exact root Process identity
     * @param previousFrontiers last committed root frontier values
     * @param nextFrontiers candidate root frontier values
     * @param terminalOutput declared return values on successful completion, otherwise empty
     * @return candidate facts to commit atomically with the Turn
     */
    @ExtensionPoint(code = EXT_CODE)
    List<DurableStore.Emission> deriveEmissions(ProcessRunId runId, UUID processId,
            List<Map<String, Object>> previousFrontiers, List<Map<String, Object>> nextFrontiers,
            Map<String, Object> terminalOutput);

    /**
     * Decides whether to request an immutable publication boundary in the same lease-fenced transaction as the
     * extracted facts and next continuation. This does not complete or cancel outstanding work.
     * Uses the exact same snapshots as {@link #deriveEmissions}; it must only read immutable material.
     * A source may repeat the request after sealing, provided it produces no further emissions.
     * Early sealing requires provider support; the first-party PostgreSQL Store supports it,
     * while MySQL rejects an explicit seal request under the current Run lease, after giving
     * any earlier termination intent precedence and before accepting candidate emissions.
     *
     * @param runId original Run identity
     * @param processId exact root Process identity
     * @param previousFrontiers last committed root frontier values
     * @param nextFrontiers candidate root frontier values
     * @param terminalOutput declared return values on successful completion, otherwise empty
     * @return whether this accepted turn closes further publication from the Run
     */
    default boolean shouldSealEmissions(ProcessRunId runId, UUID processId, List<Map<String, Object>> previousFrontiers,
            List<Map<String, Object>> nextFrontiers, Map<String, Object> terminalOutput) {
        return false;
    }
}
