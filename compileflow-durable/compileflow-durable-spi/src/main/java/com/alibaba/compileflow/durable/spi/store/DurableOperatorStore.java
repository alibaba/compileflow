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

import com.alibaba.compileflow.durable.api.outbox.OutboxEvent;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.api.run.ProcessRun;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Atomic operator-control, diagnostic projections, and persisted source inspection authority.
 *
 * @author yusu
 */
public interface DurableOperatorStore {
    Optional<ProcessRun> findRun(ProcessRunId runId);

    /**
     * Reads the root definition and RUN_CREATED attribution in one snapshot, excluding all business envelopes.
     *
     * @param runId the Run to inspect
     * @return the persisted root source, or empty when the Run is absent or retained away
     */
    Optional<RunDefinition> findRunDefinition(ProcessRunId runId);

    DurableStore.RunPage listRuns(DurableStore.RunQuery query);

    /**
     * Reads one frozen journal page. Metadata-only queries must not load fact envelopes and
     * must return null for every fact payload. Raw evidence is reserved for trusted Store callers.
     *
     * @param query Run journal snapshot, cursor, limit and evidence selection
     * @return the requested page of journal entries
     */
    DurableStore.TimelinePage listTimeline(DurableStore.TimelineQuery query);

    DurableStore.ActiveWorkPage listActiveWork(DurableStore.ActiveWorkQuery query);

    ProcessRun control(DurableStore.ControlCommand command);

    /**
     * Resolves any UNKNOWN occurrence, or known-not-executed PENDING work behind a review gate,
     * against its current authority revision. Each new DISPATCH grant and review gate advances
     * that revision. The same decision and result may replay within a resolved revision; after
     * new execution authority is granted, an older revision must be rejected as stale.
     *
     * @param command observed occurrence revision and audited decision
     * @return the owning Run after the decision, or the unchanged Run for an exact replay
     */
    ProcessRun resolveEffect(DurableStore.EffectResolution command);

    OutboxEvent resolveOutbox(DurableStore.OutboxResolution command);

    Optional<DurableStore.EffectTarget> findEffectTarget(ProcessRunId runId, UUID effectId);

    Optional<OutboxEvent> findOutbox(ProcessRunId runId, UUID eventId);

    DurableStore.OutboxPage listOutbox(DurableStore.OutboxQuery query);

    /**
     * Consistent root source and creation attribution for a Run.
     *
     * @param runId owning Run identity
     * @param rootProcess root identity and admission version
     * @param definition original stored source
     * @param admissionFact RUN_CREATED envelope, or null when unavailable
     */
    record RunDefinition(ProcessRunId runId, DurableStore.RunProcess rootProcess, DurableStore.StoredProcess definition,
            DurableStore.Envelope admissionFact) {
        public RunDefinition {
            Objects.requireNonNull(runId, "runId");
            Objects.requireNonNull(rootProcess, "rootProcess");
            Objects.requireNonNull(definition, "definition");
            if (!rootProcess.processId().equals(definition.processId())
                    || !rootProcess.processCode().equals(definition.processCode())) {
                throw new IllegalArgumentException("Run definition does not match root identity");
            }
        }
    }
}
