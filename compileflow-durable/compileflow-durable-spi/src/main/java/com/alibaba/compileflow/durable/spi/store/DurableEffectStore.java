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

import com.alibaba.compileflow.durable.api.effect.EffectReadinessCode;
import java.time.Duration;
import java.util.Optional;

/**
 * Effect occurrence claim, reconciliation, and review transitions.
 *
 * <p>Delay arguments must be nonnegative whole-millisecond durations of at most 30 days.
 * Providers reject fractional milliseconds rather than truncating the requested delay.</p>
 *
 * @author yusu
 */
public interface DurableEffectStore {
    /**
     * Claims dispatch or UNKNOWN recovery. The RECONCILE operation serves all recovery modes;
     * only a frozen RECONCILE policy consumes reconciliation attempts. MANUAL and RETRY remain
     * claimable with a zero reconciliation budget. Each successful DISPATCH claim atomically
     * advances the Effect review revision before granting execution authority. RECONCILE only
     * inspects the existing external operation and does not authorize another business execution
     * or advance that revision. Readiness release restores only the attempt charged by this claim.
     *
     * @param request requested operation and lease
     * @return one fenced claim, or empty when no work is eligible
     */
    Optional<DurableStore.EffectClaim> claimEffect(DurableStore.EffectClaimRequest request);

    /**
     * Consumes a current claim's invocation permit once, immediately before trusted adapter I/O.
     * A lost acknowledgement must not cause the caller to invoke. Readiness release and this
     * transition are mutually exclusive. This does not grant authority after lease expiry.
     * The Store checks the frozen uncertainty deadline at this decision using its own clock
     * after the original row-lock waits. An expired unbegun permit yields to UNKNOWN review;
     * a repeated begin never revokes a consumed permit or invalidates its later result evidence.
     *
     * @param lease current original Effect claim
     * @return whether this lease consumed its invocation permit
     */
    boolean beginEffectInvocation(DurableStore.EffectLease lease);

    /**
     * Records fixed encoded output from the trusted internal adapter under its original claim.
     * Requires an issued, begun attempt, original process/site binding, and the Store-computed
     * SHA-256 of the original input. Expiry or replacement does not erase evidence. This API
     * accepts no external caller assertions and does not renew a lease or grant redispatch
     * authority. A different attempt's opaque output is a diagnostic difference, not proof of
     * mutually exclusive business outcomes.
     *
     * <p>An authenticated result may settle its unresolved Effect after the Run terminates when
     * no canonical result, competing begun dispatch, or contradictory non-execution proof
     * prevents acceptance. Settlement updates evidence and active-work summaries while preserving
     * the Run's terminal outcome, completion time, stop facts, and sealed publication prefix.
     * Ordinary retention applies after the remaining outcome and delivery fences settle.</p>
     *
     * @param claim original claim that admitted the invocation
     * @param result fixed encoded output returned by that invocation
     * @return the Store receipt for the original attempt's result evidence
     */
    DurableStore.EffectResultReceipt recordEffectResult(DurableStore.EffectClaim claim, DurableStore.Envelope result);

    /**
     * Original attempt evidence remains queryable until the owning Run's retention purge.
     *
     * @param attempt exact original Effect identity and attempt token
     * @return retained evidence for that attempt, or empty when no such evidence is available
     */
    Optional<DurableStore.EffectResultEvidence> findEffectResultEvidence(DurableStore.EffectLease attempt);

    boolean markEffectUnknown(DurableStore.EffectLease lease, Duration delay, String reason);

    /**
     * Records bounded metadata for an invocation that threw after admission. Providers attach
     * the diagnostic to the original Journal fact without changing the lease or UNKNOWN transition.
     * The operational reason is not copied into the diagnostic payload.
     * @param lease original current invocation lease
     * @param delay original recovery delay
     * @param reason original operational classification
     * @param diagnostic sanitized code metadata, never an authority or arbitrary reason string
     * @return whether the original current-lease transition committed
     */
    boolean markEffectUnknown(DurableStore.EffectLease lease, Duration delay, String reason,
            EffectFailureDiagnostic diagnostic);

    /**
     * Releases unavailable work without spending an invocation attempt. Readiness and the next
     * eligible time are current operational state; repeated releases do not append Journal facts.
     * The original uncertainty time is preserved; the released lease loses its authority.
     * Attempt refunds never decrease or reuse the Effect review revision.
     *
     * @param lease current invocation authority
     * @param delay delay before the next claim
     * @param readinessCode current unavailable capability
     * @return whether the current lease committed the transition
     */
    boolean releaseEffectBeforeInvocation(DurableStore.EffectLease lease, Duration delay,
            EffectReadinessCode readinessCode);

    /**
     * Requeues a RETRY recovery claim without claiming that its external outcome is known.
     * The original uncertainty time is preserved. A termination intent sends this uncertain
     * retry to operator review; it cannot be safely revoked.
     *
     * @param lease current recovery authority
     * @param delay delay before dispatch eligibility
     * @return whether the current lease committed the transition
     */
    boolean scheduleEffectRedispatch(DurableStore.EffectLease lease, Duration delay);

    /**
     * Commits a reconciler's confirmed-not-executed fact under the current lease. The fact
     * clears uncertainty independently of the dispatch budget: remaining budget schedules
     * PENDING work; exhausted budget leaves known-safe PENDING work behind an operator gate.
     * A concurrent termination intent safely cancels either form of known-safe work.
     *
     * @param lease current RECONCILE authority under a RECONCILE recovery policy
     * @param delay delay before dispatch eligibility when budget remains
     * @return whether the current lease committed the fact
     */
    boolean confirmEffectNotExecuted(DurableStore.EffectLease lease, Duration delay);

    /**
     * Stops automatic work under a current lease and requests operator review, unless known-safe
     * work can settle an existing termination intent. A begun invocation or an earlier unresolved
     * outcome remains UNKNOWN. Only a DISPATCH claim whose invocation
     * permit was never consumed and whose occurrence has no earlier uncertainty may become
     * known-safe PENDING review. Providers revoke and refund the current unbegun claim without
     * decreasing its review revision or removing earlier attempt evidence. Review, lease
     * revocation, Journal facts, and Outbox notification commit atomically. When termination is
     * already requested, known-safe work is revoked and settled without creating a review gate,
     * review fact, or review notification.
     *
     * @param lease current original Effect claim
     * @param reason redacted review category; not evidence about whether invocation occurred
     * @return whether the current lease committed the transition
     */
    boolean requireEffectReview(DurableStore.EffectLease lease, String reason);
}
