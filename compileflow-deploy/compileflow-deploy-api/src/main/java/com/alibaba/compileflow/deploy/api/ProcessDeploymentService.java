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
package com.alibaba.compileflow.deploy.api;

import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.deploy.api.command.AbortRolloutCommand;
import com.alibaba.compileflow.deploy.api.command.CreateRolloutCommand;
import com.alibaba.compileflow.deploy.api.command.PromoteRolloutCommand;
import com.alibaba.compileflow.deploy.api.command.PublishProcessVersionCommand;
import com.alibaba.compileflow.deploy.api.command.RollbackRolloutCommand;
import com.alibaba.compileflow.deploy.api.command.RetireAliasCommand;
import com.alibaba.compileflow.deploy.api.command.UpdateCanaryWeightCommand;
import com.alibaba.compileflow.deploy.api.error.DeploymentErrorCode;
import com.alibaba.compileflow.deploy.api.error.DeploymentException;
import com.alibaba.compileflow.deploy.api.rollout.ProcessRollout;
import com.alibaba.compileflow.deploy.api.rollout.RolloutEventPage;
import com.alibaba.compileflow.deploy.api.rollout.RolloutPage;
import com.alibaba.compileflow.deploy.api.rollout.RolloutQuery;
import com.alibaba.compileflow.deploy.api.version.PublishedProcessPage;
import com.alibaba.compileflow.deploy.api.version.PublishedProcessQuery;
import com.alibaba.compileflow.deploy.api.routing.ProcessAliasState;
import com.alibaba.compileflow.deploy.api.version.PublishedProcessVersion;
import com.alibaba.compileflow.deploy.api.version.ProcessPublicationPreview;
import com.alibaba.compileflow.deploy.api.version.PublishedVersionPage;
import com.alibaba.compileflow.deploy.api.version.PublishedVersionQuery;
import java.util.Optional;

/**
 * Control-plane facade for CompileFlow deployment operations.
 *
 * <h2>Operation Semantics</h2>
 * <p>The service persists authoritative state in the deployment repositories.
 * An authority-only composition commits state for direct readers without routing delivery.
 * When configured, runtime projection starts only after the Alias transaction commits. An embedded
 * composition waits for process-local readiness of the committed Alias revision or a newer one
 * before a route-changing method returns successfully. A distributed composition dispatches the
 * committed outbox asynchronously; rollout completion does not establish readiness on every node.
 * Repository state remains the source of truth in every composition.
 *
 * <p>A local activation failure can be reported after the authoritative transaction
 * has committed and cannot roll that transaction back. Callers must retain rollout
 * idempotency keys, re-read the Alias and rollout after an ambiguous failure, and use
 * deployment diagnostics to distinguish committed intent from runtime convergence.
 * {@link DeploymentException#getCommitOutcome()} reports whether the requested authoritative
 * state was observed as committed, this attempt did not commit, or commit is unknown.
 * A NOT_COMMITTED result does not rule out an earlier attempt. UNKNOWN is not evidence of
 * rollback. Retry publication with the same Version and content, create/rollback/retire with the
 * same command and idempotency key, and reconcile revision-checked commands before resubmission.
 *
 * <p>{@link #publish(PublishProcessVersionCommand)} validates the immutable source identity,
 * stores its exact content and digest, and projects that persisted winner to the configured
 * artifact transport. It neither compiles a node-local runtime nor changes an Alias.
 * Creating a rollout, rollback or retirement uses a scoped idempotency key and Alias revision precondition.
 * Updating, promoting or aborting an existing rollout checks its expected revision. Every
 * mutation records the caller-supplied actor in the audit history; the host authenticates the actor.
 *
 * @author yusu
 */
public interface ProcessDeploymentService {
    /**
     * Finds one immutable published process version.
     *
     * @param ref exact published-version reference
     * @return published version when present
     */
    Optional<PublishedProcessVersion> getVersion(ProcessRef.Version ref);

    /**
     * Ensures the artifact projection of an already committed Version after a publication retry.
     * The caller must verify the original request identity before requesting repair. This operation
     * neither publishes new source nor changes an Alias. Implementations that project artifacts
     * must override the default, which is for direct readers of the authoritative Store.
     *
     * @param ref previously verified immutable Version
     */
    default void ensureArtifactProjected(ProcessRef.Version ref) {
        java.util.Objects.requireNonNull(ref, "ref");
    }

    /**
     * Ensures the configured artifact transport contains the exact persisted version. Use this
     * after verifying a publication replay when the original source may no longer be available.
     * The default verifies the immutable version before calling {@link #ensureArtifactProjected}.
     * This operation neither publishes a new version nor changes any Alias.
     *
     * @param ref exact published-version reference
     * @throws DeploymentException if the version is missing or its projection cannot be confirmed
     */
    default void ensurePublishedArtifact(ProcessRef.Version ref) {
        java.util.Objects.requireNonNull(ref, "ref");
        var published = getVersion(ref)
            .orElseThrow(() -> DeploymentException.fromRef(DeploymentErrorCode.VERSION_NOT_FOUND,
                    "Target version is not published", ref));
        if (!ref.equals(published.getRef())) {
            throw DeploymentException.fromRef(DeploymentErrorCode.STORAGE_ERROR,
                    "Store returned a different Version identity", ref);
        }
        ensureArtifactProjected(ref);
    }

    /**
     * Lists immutable versions for one process identity with explicit pagination.
     *
     * @param query process identity, optional version prefix, and pagination
     * @return matching published-version page in newest-first order
     */
    PublishedVersionPage listVersions(PublishedVersionQuery query);

    /**
     * Lists distinct codes with an immutable published version, independently of drafts and Aliases.
     * New publications behind a cursor are visible on a new traversal; pages are not a snapshot.
     *
     * @param query namespace, optional literal code prefix, and bounded keyset pagination
     * @return distinct codes in ascending, case-sensitive order
     */
    PublishedProcessPage listPublishedProcesses(PublishedProcessQuery query);

    /**
     * Counts distinct process identities that have at least one live committed Alias.
     *
     * <p>A published version is not considered active until an Alias routes to it.
     * Multiple Aliases for the same process are counted once.
     *
     * @param namespace process namespace
     * @return number of process identities with at least one live Alias in the namespace
     */
    long countProcessesWithLiveAliases(String namespace);

    /**
     * Finds the authoritative state of one published Alias.
     *
     * @param ref exact Alias reference
     * @return live or retired Alias state, empty only if never created
     */
    Optional<ProcessAliasState> getAlias(ProcessRef.Alias ref);

    /**
     * Creates an idempotent rollout and commits its initial Alias mutation.
     *
     * @param command rollout specification and idempotency key
     * @return authoritative rollout snapshot
     */
    ProcessRollout createRollout(CreateRolloutCommand command);

    /**
     * Retires the authoritative route. Admissions observing the retired revision are rejected;
     * Core runtimes converge according to the configured deployment topology. This operation
     * neither deletes published Versions nor cancels already admitted executions. Promote or
     * abort an active canary first.
     * The retired Alias retains its revision; an all-at-once rollout can reactivate it.
     * Replaying the same retirement request returns the original rollout even after reactivation;
     * read {@link #getAlias(ProcessRef.Alias)} for current authoritative state.
     *
     * @param command retirement request with expected revision and idempotency key
     * @return completed retirement rollout
     */
    ProcessRollout retireAlias(RetireAliasCommand command);

    /**
     * Finds a rollout by its stable operation id.
     *
     * @param rolloutId rollout id
     * @return rollout snapshot when present
     */
    Optional<ProcessRollout> getRollout(String rolloutId);

    /**
     * Lists rollout history using control-plane filters.
     *
     * @param query filters and pagination
     * @return matching rollout page
     */
    RolloutPage listRollouts(RolloutQuery query);

    /**
     * Returns one bounded page of append-only audit events for a rollout.
     *
     * <p>Events are ordered by increasing sequence. Later inserts remain eligible for subsequent
     * pages; an empty or final page has no continuation.</p>
     *
     * @param rolloutId rollout id
     * @param afterSequence exclusive lower bound, zero for the first page
     * @param limit maximum returned events, between 1 and {@link RolloutEventPage#MAX_PAGE_SIZE}
     * @return events and an exact continuation sequence when more events exist
     */
    RolloutEventPage listRolloutEvents(String rolloutId, long afterSequence, int limit);

    /**
     * Changes the candidate traffic weight using revision-based concurrency control.
     *
     * @param command canary update command
     * @return updated rollout
     */
    ProcessRollout updateCanaryWeight(UpdateCanaryWeightCommand command);

    /**
     * Promotes the candidate to the sole stable Alias version.
     *
     * @param command promotion command
     * @return completed rollout
     */
    ProcessRollout promoteRollout(PromoteRolloutCommand command);

    /**
     * Aborts a canary and restores the baseline captured at creation time.
     *
     * @param command abort command
     * @return aborted rollout
     */
    ProcessRollout abortRollout(AbortRolloutCommand command);

    /**
     * Creates a new all-at-once rollout to an earlier rollout's captured baseline.
     *
     * @param command source rollout, idempotency key, Alias revision, and actor
     * @return newly created rollback rollout
     */
    ProcessRollout rollbackRollout(RollbackRolloutCommand command);

    /**
     * Checks a publication request without storing or projecting an artifact or changing any route.
     * A matching immutable Version returns its original digest and bindings. For a new Version,
     * validation includes the source, exact direct dependencies and encoded artifact limits.
     * This check neither reserves a Version nor establishes runtime readiness. A later
     * {@link #publish(PublishProcessVersionCommand)} independently checks the command.
     *
     * @param command publication request including actor, metadata and optional digest precondition
     * @return observed artifact identity and direct call sites
     * @throws DeploymentException if the check fails. The default service reports
     *         {@link DeploymentException.CommitOutcome#NOT_COMMITTED} for this read-only attempt.
     * @throws UnsupportedOperationException when the implementation does not support a read-only check
     */
    default ProcessPublicationPreview previewPublication(PublishProcessVersionCommand command) {
        throw new UnsupportedOperationException("Read-only publication preview is not supported");
    }

    /**
     * Publishes a new immutable process version without changing an Alias.
     *
     * @param command publish command containing source, actor, and metadata
     * @return authoritative immutable published version
     */
    PublishedProcessVersion publish(PublishProcessVersionCommand command);
}
