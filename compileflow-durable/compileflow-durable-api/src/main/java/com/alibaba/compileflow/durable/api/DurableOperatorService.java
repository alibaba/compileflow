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
package com.alibaba.compileflow.durable.api;

import com.alibaba.compileflow.durable.api.command.OutboxResolutionDecision;
import com.alibaba.compileflow.durable.api.command.PauseRunCommand;
import com.alibaba.compileflow.durable.api.command.ResolveEffectCommand;
import com.alibaba.compileflow.durable.api.command.ResolveOutboxEventCommand;
import com.alibaba.compileflow.durable.api.command.ResumeRunCommand;
import com.alibaba.compileflow.durable.api.work.ActiveWorkPage;
import com.alibaba.compileflow.durable.api.work.ActiveWorkQuery;
import com.alibaba.compileflow.durable.api.outbox.OutboxEventPage;
import com.alibaba.compileflow.durable.api.outbox.OutboxEventQuery;
import com.alibaba.compileflow.durable.api.outbox.OutboxEvent;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.api.run.ProcessRunDefinition;
import com.alibaba.compileflow.durable.api.run.ProcessRunPage;
import com.alibaba.compileflow.durable.api.run.ProcessRunQuery;
import com.alibaba.compileflow.durable.api.run.ProcessRun;
import com.alibaba.compileflow.durable.api.timeline.ProcessTimelinePage;
import com.alibaba.compileflow.durable.api.timeline.ProcessTimelineQuery;
import java.util.Optional;

/**
 * Operator-facing query and recovery service.
 *
 * <p>Obtain the stable, borrowed view from {@link DurableProcessEngine#operator()}. All operations
 * share that engine's lifecycle. This service does not execute Process actions or continuation turns.
 * Its control commands can update persisted Run state.
 * Status queries are payload-blind; {@link #getRunDefinition(ProcessRunId)} exposes original source
 * and must be authorized separately by the host. Confirming a typed Effect result reads its stored
 * value schema to validate and encode that result without loading executable actions.
 * A transport exposing this interface must derive the actor from an
 * authenticated principal, authorize the exact operation and resource, enforce any required
 * approval, rate-limit both mutations and query traversal, and export the resulting audit
 * evidence.</p>
 *
 * <p>Query failures are reported by exception, not by an empty result or page.</p>
 *
 * @author yusu
 */
public interface DurableOperatorService {
    /**
     * Returns the currently visible, payload-blind Run state.
     *
     * <p>This has the same contract as {@link DurableProcessEngine#getRun(ProcessRunId)}. An empty
     * result means no Run is visible to this read: admission may still be in flight, or retention
     * may have hidden or deleted an admitted Run. It does not prove that admission never committed.</p>
     *
     * @param runId exact Run identity
     * @return currently visible Run, if any
     */
    Optional<ProcessRun> getRun(ProcessRunId runId);

    /**
     * Reads the exact persisted root definition and frozen admission attribution without consulting
     * Deploy or materializing business state. Source can contain sensitive literals; the host must
     * authorize source access independently from status access.
     *
     * <p>Run visibility has the same limits as {@link #getRun(ProcessRunId)}.</p>
     *
     * @param runId the Run to inspect
     * @return currently visible persisted source, if any
     */
    Optional<ProcessRunDefinition> getRunDefinition(ProcessRunId runId);

    /**
     * Returns a bounded payload-blind page of currently visible Runs matching the typed query.
     *
     * <p>This has the same contract as {@link DurableProcessEngine#listRuns(ProcessRunQuery)}.</p>
     *
     * @param query filters, keyset position, and page bound
     * @return matching visible Runs and optional continuation
     */
    ProcessRunPage listRuns(ProcessRunQuery query);

    /**
     * Lists one page from a frozen, payload-blind Run Timeline.
     *
     * <p>A first-page request captures the retained Run's current Journal
     * sequence. Continuations never include later events. A missing or
     * retained-away Run fails with {@code RUN_NOT_FOUND}; it is not reported
     * as an empty successful history.</p>
     *
     * @param query exact Run, order, and bounded page request
     * @return one authoritative redaction-safe Timeline page
     */
    ProcessTimelinePage listTimeline(ProcessTimelineQuery query);

    /**
     * Lists one bounded page of the Run's unresolved Wait, Timer, and Effect occurrences.
     *
     * <p>A missing or retained-away Run fails with {@code RUN_NOT_FOUND}. An empty page means no
     * unresolved occurrences match the requested page; it does not stand for a missing Run.</p>
     *
     * @param query exact Run and bounded continuation request
     * @return one authoritative active-work page
     */
    ActiveWorkPage listActiveWork(ActiveWorkQuery query);

    /**
     * Stops admitting new business execution for one non-terminal Run.
     *
     * <p>Already-issued execution authority converges cooperatively, so the
     * returned control state may be {@code PAUSE_REQUESTED} before it becomes
     * {@code PAUSED}.</p>
     *
     * @param command audited pause command
     * @return authoritative Run after the transition or its current equivalent
     */
    ProcessRun pauseRun(PauseRunCommand command);

    /**
     * Restores business-execution admission or withdraws an outstanding Pause
     * request for one non-terminal Run.
     *
     * @param command audited resume command
     * @return authoritative Run after the transition or its current equivalent
     */
    ProcessRun resumeRun(ResumeRunCommand command);

    /**
     * Reads one currently visible, payload-blind Outbox delivery record owned by the exact Run.
     *
     * <p>An empty result means no event with both identities is currently visible. Its creation may
     * still be in flight, or retention may have hidden or removed the event or its owning Run.
     * Absence does not prove that the event was never committed or delivered.</p>
     *
     * @param runId owning Run
     * @param eventId exact Outbox event identity
     * @return currently visible record for the owning Run, if any
     */
    Optional<OutboxEvent> getOutboxEvent(ProcessRunId runId, String eventId);

    /**
     * Lists a bounded, payload-blind page of currently visible Outbox records.
     *
     * @param query immutable filter and typed keyset cursor
     * @return matching visible records and optional continuation
     */
    OutboxEventPage listOutboxEvents(OutboxEventQuery query);

    /**
     * Applies an audited resolution to one uncertain Effect or known-not-executed Effect requiring review.
     *
     * <p>Known-not-executed work can only be retried or failed; it cannot be confirmed successful.
     * A successful resolution records the operator's decision, not independent proof of the external outcome.</p>
     *
     * @param command audited Effect resolution command
     * @return committed owning Run
     */
    ProcessRun resolveEffect(ResolveEffectCommand command);

    /**
     * Applies an audited {@link OutboxResolutionDecision#RETRY
     * retry} or {@link OutboxResolutionDecision#ABANDON abandon}
     * decision to one unresolved or retriable Outbox delivery after operator reconciliation.
     *
     * @param command audited Outbox resolution command
     * @return committed Outbox event
     */
    OutboxEvent resolveOutboxEvent(ResolveOutboxEventCommand command);
}
