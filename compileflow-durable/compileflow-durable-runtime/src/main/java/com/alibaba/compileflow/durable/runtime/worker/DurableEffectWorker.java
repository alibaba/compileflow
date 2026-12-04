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

import com.alibaba.compileflow.durable.api.effect.EffectReconcileOutcome;
import com.alibaba.compileflow.durable.api.effect.EffectRecoveryPlan;
import com.alibaba.compileflow.durable.api.effect.EffectReadinessCode;
import com.alibaba.compileflow.durable.runtime.action.DurableActionInvoker;
import com.alibaba.compileflow.durable.runtime.kernel.InvalidDurableStateException;
import com.alibaba.compileflow.durable.runtime.observability.DurableRuntimeMetrics;
import com.alibaba.compileflow.durable.runtime.observability.DurableRuntimeMetrics.Operation;
import com.alibaba.compileflow.durable.runtime.observability.DurableRuntimeMetrics.Outcome;
import com.alibaba.compileflow.durable.runtime.process.DurableProcessRuntimeManager;
import com.alibaba.compileflow.durable.runtime.process.DurableProcessRuntime;
import com.alibaba.compileflow.durable.spi.store.DurableEffectStore;
import com.alibaba.compileflow.durable.spi.store.EffectFailureDiagnostic;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.engine.core.runtime.action.ProcessActionInvoker.InvalidInvocationInputException;
import com.alibaba.compileflow.engine.core.semantic.plan.ActionPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.ReconcilePlan;
import com.alibaba.compileflow.common.text.UnicodeText;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Executes already-committed Effect occurrences outside database transactions.
 *
 * <p>A normal return at the typed invocation boundary proves that the business call returned.
 * Subsequent caller-side casts, unboxing and output mapping failures require review, not redispatch.
 * Exceptions before normal return retain the existing admission and uncertainty contract.</p>
 *
 * @author yusu
 */
public final class DurableEffectWorker {
    private static final int COMPLETION_COMMIT_ATTEMPTS = 3;
    private final DurableEffectStore store;
    private final DurableProcessRuntimeManager processes;
    private final DurableActionInvoker actions;
    private final DurableEffectWorkerOptions options;
    private final DurableLeaseRenewer leases;
    private final DurableRuntimeMetrics metrics;

    public DurableEffectWorker(DurableEffectStore store, DurableProcessRuntimeManager processes,
            DurableActionInvoker actions, DurableEffectWorkerOptions options, DurableLeaseRenewer leases) {
        this(store, processes, actions, options, leases, new DurableRuntimeMetrics());
    }

    public DurableEffectWorker(DurableEffectStore store, DurableProcessRuntimeManager processes,
            DurableActionInvoker actions, DurableEffectWorkerOptions options, DurableLeaseRenewer leases,
            DurableRuntimeMetrics metrics) {
        this.store = Objects.requireNonNull(store, "store");
        this.processes = Objects.requireNonNull(processes, "processes");
        this.actions = Objects.requireNonNull(actions, "actions");
        this.options = Objects.requireNonNull(options, "options");
        this.leases = Objects.requireNonNull(leases, "leases");
        this.metrics = Objects.requireNonNull(metrics, "metrics");
    }

    /**
     * Claims at most one occurrence for the requested operation, without falling back to
     * the other operation. The Coordinator reserves the operation's execution slot before
     * invoking this method; direct callers own their execution admission.
     */
    public boolean runOnce(DurableStore.EffectOperation operation) {
        return runOnce(operation, () -> {});
    }

    // Coordinator-only notification: the execution slot is reserved before this claim.
    boolean runOnce(DurableStore.EffectOperation operation, Runnable onClaimed) {
        Objects.requireNonNull(operation, "operation");
        Objects.requireNonNull(onClaimed, "onClaimed");
        Optional<DurableStore.EffectClaim> claimed = store.claimEffect(
                new DurableStore.EffectClaimRequest(options.workerId(), operation, leases.leaseDuration(),
                        options.claimSelector()));
        if (claimed.isEmpty()) {
            return false;
        }
        DurableStore.EffectClaim claim = claimed.orElseThrow();
        metrics.record(operation(claim), Outcome.CLAIMED);
        DurableLeaseRenewer.Handle heartbeat = leases.trackEffect(claim.lease());
        try {
            onClaimed.run();
            processEffectClaim(claim);
        } finally {
            heartbeat.close();
        }
        return true;
    }

    private void processEffectClaim(DurableStore.EffectClaim claim) {
        if (claim.unknownSince() != null && deadlineExceeded(claim, claim.recoveryPlan())) {
            record(operation(claim), store.requestEffectReview(claim.lease(), "EFFECT_DEADLINE_EXCEEDED"),
                    Outcome.REVIEW_REQUIRED);
            return;
        }
        if (claim.operation() == DurableStore.EffectOperation.RECONCILE && handleRecoveryWithoutInvocation(claim)) {
            return;
        }
        final DurableProcessRuntime loaded;
        try {
            loaded = processes.loadRuntime(claim.processId());
        } catch (RuntimeException | LinkageError unavailable) {
            releaseNotReady(claim, EffectReadinessCode.PROCESS_RUNTIME_NOT_READY);
            return;
        }
        DurableActionInvoker programActions =
                actions.withScriptPrograms(loaded.scriptPrograms()).withValueMappings(loaded.valueMappings());
        ActionPlan action = action(loaded, claim.elementId());
        if (action == null
                || (claim.operation() == DurableStore.EffectOperation.DISPATCH
                && !programActions.isStructurallyReady(action))) {
            releaseNotReady(claim, EffectReadinessCode.ACTION_NOT_READY);
            return;
        }
        final Map<String, Object> input;
        try {
            input = loaded.valueSerializer().decodeEffectInput(claim.elementId(), claim.input().payload());
        } catch (InvalidDurableStateException invalid) {
            record(operation(claim), store.requestEffectReview(claim.lease(), "EFFECT_INPUT_INVALID"),
                    Outcome.REVIEW_REQUIRED);
            return;
        } catch (RuntimeException | LinkageError unavailable) {
            releaseNotReady(claim, EffectReadinessCode.ACTION_NOT_READY);
            return;
        }
        if (claim.operation() == DurableStore.EffectOperation.DISPATCH) {
            dispatch(claim, loaded, programActions, action, input);
        } else {
            reconcile(claim, loaded, programActions, action, input);
        }
    }

    private void dispatch(DurableStore.EffectClaim claim, DurableProcessRuntime loaded, DurableActionInvoker actions,
            ActionPlan action, Map<String, Object> input) {
        InvocationAdmission admission = new InvocationAdmission(claim);
        boolean interrupted = false;
        final Object raw;
        try {
            raw = actions
                .withInvocationGuard(admission::confirm)
                .withInvocationBoundary(admission)
                .invokeRaw(action, input, claim.lease().effectId().toString());
        } catch (LeaseLostException lost) {
            metrics.record(Operation.EFFECT_DISPATCH, Outcome.LEASE_LOST);
            return;
        } catch (Exception | LinkageError uncertain) {
            interrupted = uncertain instanceof InterruptedException;
            if (admission.returned) {
                record(operation(claim), store.requestEffectReview(claim.lease(), "EFFECT_RESULT_ENCODING_FAILED"),
                        Outcome.REVIEW_REQUIRED);
                return;
            }
            if (!admission.entered) {
                if (uncertain instanceof InvalidInvocationInputException) {
                    record(operation(claim), store.requestEffectReview(claim.lease(), "EFFECT_INPUT_INVALID"),
                            Outcome.REVIEW_REQUIRED);
                } else {
                    releaseNotReady(claim, EffectReadinessCode.ACTION_NOT_READY);
                }
                return;
            }
            record(Operation.EFFECT_DISPATCH,
                    store.markEffectUnknown(claim.lease(), recoveryDelay(claim.recoveryPlan()), boundedReason(uncertain),
                            EffectFailureDiagnostic.from(uncertain)), Outcome.UNKNOWN);
            return;
        } finally {
            try {
                admission.close();
            } finally {
                if (interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        }
        completeKnownResult(claim, loaded, actions, action, raw);
    }

    /**
     * Maps and commits a result after the invocation adapter returned normally.
     */
    private void completeKnownResult(DurableStore.EffectClaim claim, DurableProcessRuntime loaded,
            DurableActionInvoker actions, ActionPlan action, Object raw) {
        final DurableStore.Envelope result;
        try {
            Map<String, Object> output = actions.mapResult(action, raw);
            result = new DurableStore.Envelope(loaded.valueSerializer().encodeEffectOutput(claim.elementId(), output));
        } catch (VirtualMachineError | ThreadDeath fatal) {
            throw fatal;
        } catch (Exception | Error invalidResult) {
            try {
                record(operation(claim), store.requestEffectReview(claim.lease(), "EFFECT_RESULT_ENCODING_FAILED"),
                        Outcome.REVIEW_REQUIRED);
            } finally {
                if (invalidResult instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
            }
            return;
        }
        // Retry only the original attempt and fixed bytes. Evidence remains admissible after
        // lease loss; neither this receipt nor a retry grants another invocation permit.
        for (int attempt = 0; attempt < COMPLETION_COMMIT_ATTEMPTS; attempt++) {
            try {
                DurableStore.EffectResultReceipt receipt = store.recordEffectResult(claim, result);
                metrics.record(operation(claim),
                        switch (receipt) {
                            case ACCEPTED -> Outcome.RESULT_ACCEPTED;
                            case RETAINED -> Outcome.RESULT_RETAINED;
                            case DIFFERENT -> Outcome.RESULT_DIFFERENT;
                            case CONFLICT -> Outcome.RESULT_CONFLICT;
                            case REJECTED -> Outcome.RESULT_REJECTED;
                        });
                return;
            } catch (RuntimeException commitFailure) {
                if (attempt + 1 == COMPLETION_COMMIT_ATTEMPTS) {
                    record(operation(claim), store.requestEffectReview(claim.lease(), "EFFECT_RESULT_COMMIT_FAILED"),
                            Outcome.REVIEW_REQUIRED);
                }
            }
        }
    }

    /**
     * Handles recovery decisions that need no application callback; true means the claim was handled.
     */
    private boolean handleRecoveryWithoutInvocation(DurableStore.EffectClaim claim) {
        EffectRecoveryPlan policy = claim.recoveryPlan();
        if (policy.mode() == EffectRecoveryPlan.Mode.MANUAL) {
            record(Operation.EFFECT_RECONCILE, store.requestEffectReview(claim.lease(), "MANUAL_EFFECT_OUTCOME_UNKNOWN"),
                    Outcome.REVIEW_REQUIRED);
            return true;
        }
        if (policy.mode() == EffectRecoveryPlan.Mode.RETRY) {
            if (claim.dispatchAttempts() >= policy.maxAttempts()) {
                record(Operation.EFFECT_RECONCILE,
                        store.requestEffectReview(claim.lease(), "EFFECT_DISPATCH_ATTEMPTS_EXHAUSTED"),
                        Outcome.REVIEW_REQUIRED);
            } else {
                record(Operation.EFFECT_RECONCILE, store.scheduleEffectRedispatch(claim.lease(), recoveryDelay(policy)),
                        Outcome.RETRY_SCHEDULED);
            }
            return true;
        }
        if (claim.reconcileAttempts() > policy.maxReconcileAttempts()) {
            record(Operation.EFFECT_RECONCILE,
                    store.requestEffectReview(claim.lease(), "EFFECT_RECONCILE_ATTEMPTS_EXHAUSTED"),
                    Outcome.REVIEW_REQUIRED);
            return true;
        }
        return false;
    }

    private void reconcile(DurableStore.EffectClaim claim, DurableProcessRuntime loaded, DurableActionInvoker actions,
            ActionPlan action, Map<String, Object> input) {
        EffectRecoveryPlan policy = claim.recoveryPlan();
        ReconcilePlan reconcile = action.effectPolicy().reconcileAction();
        if (reconcile == null || !actions.isStructurallyReady(reconcile)) {
            releaseNotReady(claim, EffectReadinessCode.RECONCILE_ACTION_NOT_READY);
            return;
        }
        InvocationAdmission admission = new InvocationAdmission(claim);
        boolean interrupted = false;
        final Object raw;
        try {
            raw = actions
                .withInvocationGuard(admission::confirm)
                .invokeRaw(reconcile, input, claim.lease().effectId().toString());
        } catch (LeaseLostException lost) {
            metrics.record(Operation.EFFECT_RECONCILE, Outcome.LEASE_LOST);
            return;
        } catch (Exception | LinkageError stillUnknown) {
            interrupted = stillUnknown instanceof InterruptedException;
            if (!admission.entered) {
                if (stillUnknown instanceof InvalidInvocationInputException) {
                    record(operation(claim), store.requestEffectReview(claim.lease(), "EFFECT_RECONCILE_INPUT_INVALID"),
                            Outcome.REVIEW_REQUIRED);
                } else {
                    releaseNotReady(claim, EffectReadinessCode.RECONCILE_ACTION_NOT_READY);
                }
                return;
            }
            record(Operation.EFFECT_RECONCILE,
                    store.markEffectUnknown(claim.lease(), recoveryDelay(policy), boundedReason(stillUnknown),
                            EffectFailureDiagnostic.from(stillUnknown)), Outcome.UNKNOWN);
            return;
        } finally {
            try {
                admission.close();
            } finally {
                if (interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        }
        if (raw instanceof EffectReconcileOutcome.ConfirmedResult<?> confirmed) {
            completeKnownResult(claim, loaded, actions, action, confirmed.value());
        } else if (raw instanceof EffectReconcileOutcome.ConfirmedNotExecuted<?>) {
            record(Operation.EFFECT_RECONCILE, store.confirmEffectNotExecuted(claim.lease(), recoveryDelay(policy)),
                    claim.dispatchAttempts() >= policy.maxAttempts() ? Outcome.REVIEW_REQUIRED : Outcome.RETRY_SCHEDULED);
        } else {
            String reason = raw instanceof EffectReconcileOutcome.StillUnknown<?>
                    ? "RECONCILE_STILL_UNKNOWN"
                    : "INVALID_RECONCILE_RESULT";
            record(Operation.EFFECT_RECONCILE, store.markEffectUnknown(claim.lease(), recoveryDelay(policy), reason),
                    Outcome.UNKNOWN);
        }
    }

    private final class InvocationAdmission
            implements com.alibaba.compileflow.engine.core.runtime.action.InvocationBoundary {
        private final DurableStore.EffectClaim claim;
        private boolean entered;
        private boolean returned;
        private EffectInvocation invocation;

        private InvocationAdmission(DurableStore.EffectClaim claim) {
            this.claim = claim;
        }

        private void confirm() {
            if (!leases.confirmEffect(claim.lease()) || !store.beginEffectInvocation(claim.lease())) {
                throw new LeaseLostException();
            }
            entered = true;
            invocation = EffectInvocation.enter(claim, Instant.now());
        }

        @Override
        public void beginInvocation() {
            if (!entered) {
                throw new IllegalStateException("Effect invocation is not admitted");
            }
        }

        @Override
        public void invocationReturned() {
            returned = true;
        }

        private void close() {
            if (invocation != null) {
                EffectInvocation.exit(invocation);
            }
        }
    }

    private static final class LeaseLostException extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }

    private void releaseNotReady(DurableStore.EffectClaim claim, EffectReadinessCode readinessCode) {
        Operation operation = operation(claim);
        record(operation, store.releaseEffectBeforeInvocation(claim.lease(), options.readinessBackoff(), readinessCode),
                Outcome.READINESS_BACKOFF);
    }

    private void record(Operation operation, boolean applied, Outcome outcome) {
        metrics.record(operation, applied ? outcome : Outcome.LEASE_LOST);
    }

    private static Operation operation(DurableStore.EffectClaim claim) {
        return claim.operation() == DurableStore.EffectOperation.DISPATCH
                ? Operation.EFFECT_DISPATCH
                : Operation.EFFECT_RECONCILE;
    }

    private static ActionPlan action(DurableProcessRuntime loaded, String elementId) {
        var node = loaded.machinePlan().semanticPlan().getNodes().get(elementId);
        if (node == null) {
            return null;
        }
        var operation = node.operation();
        return operation instanceof ActionPlan action && action.effectPolicy() != null ? action : null;
    }

    private Duration recoveryDelay(EffectRecoveryPlan policy) {
        return policy.recoveryDelay() == null ? Duration.ZERO : policy.recoveryDelay();
    }

    private boolean deadlineExceeded(DurableStore.EffectClaim claim, EffectRecoveryPlan policy) {
        return policy.maxRecoveryDuration() != null
                && !claim.authorityTime().isBefore(claim.unknownSince().plus(policy.maxRecoveryDuration()));
    }

    private static String boundedReason(Throwable failure) {
        String value = failure.getClass().getName();
        return UnicodeText.truncateCodePoints(value, 2048);
    }
}
