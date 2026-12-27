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

import com.alibaba.compileflow.common.text.UnicodeText;
import com.alibaba.compileflow.durable.api.wait.WaitOutcome;
import com.alibaba.compileflow.durable.api.run.RunRetryCode;
import com.alibaba.compileflow.durable.api.validation.DurableScheduleTime;
import com.alibaba.compileflow.durable.api.validation.DurablePayload;
import com.alibaba.compileflow.durable.api.error.DurableErrorCode;
import com.alibaba.compileflow.durable.api.error.DurableProcessException;
import com.alibaba.compileflow.durable.spi.emission.DurableTurnEmissionSource;
import com.alibaba.compileflow.durable.runtime.action.DurableActionInvoker;
import com.alibaba.compileflow.durable.runtime.codec.DurableEncodingLimitException;
import com.alibaba.compileflow.durable.runtime.codec.DurableKernelJsonCodec;
import com.alibaba.compileflow.durable.runtime.codec.DurableValueSerializer;
import com.alibaba.compileflow.durable.runtime.codec.RunContinuationCodec;
import com.alibaba.compileflow.durable.runtime.kernel.InvalidDurableStateException;
import com.alibaba.compileflow.durable.runtime.kernel.BoundaryCompletion;
import com.alibaba.compileflow.durable.runtime.kernel.BoundaryKind;
import com.alibaba.compileflow.durable.runtime.kernel.ProcessCallRequest;
import com.alibaba.compileflow.durable.runtime.kernel.ContinuationSnapshot;
import com.alibaba.compileflow.durable.runtime.kernel.EffectRequest;
import com.alibaba.compileflow.durable.runtime.kernel.FrontierId;
import com.alibaba.compileflow.durable.runtime.kernel.FrontierSnapshot;
import com.alibaba.compileflow.durable.runtime.kernel.FrontierStepResult;
import com.alibaba.compileflow.durable.runtime.kernel.MachineTurnResult;
import com.alibaba.compileflow.durable.runtime.kernel.OccurrenceKey;
import com.alibaba.compileflow.durable.runtime.kernel.OccurrenceResult;
import com.alibaba.compileflow.durable.runtime.kernel.ResumeDescriptor;
import com.alibaba.compileflow.durable.runtime.kernel.RunContinuation;
import com.alibaba.compileflow.durable.runtime.kernel.RunContinuation.ProcessInvocation;
import com.alibaba.compileflow.durable.runtime.kernel.RunContinuation.ReturnAddress;
import com.alibaba.compileflow.durable.runtime.kernel.TimerRequest;
import com.alibaba.compileflow.durable.runtime.kernel.TurnBudget;
import com.alibaba.compileflow.durable.runtime.kernel.WaitRequest;
import com.alibaba.compileflow.durable.runtime.observability.DurableRuntimeMetrics;
import com.alibaba.compileflow.durable.runtime.observability.DurableRuntimeMetrics.Operation;
import com.alibaba.compileflow.durable.runtime.observability.DurableRuntimeMetrics.Outcome;
import com.alibaba.compileflow.durable.runtime.process.DurableProcessRuntimeManager;
import com.alibaba.compileflow.durable.runtime.process.DurableProcessRuntime;
import com.alibaba.compileflow.durable.runtime.program.DurableExecutionContext;
import com.alibaba.compileflow.durable.spi.wait.DurableWaitDescriptionProvider;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.durable.spi.store.DurableTurnStore;
import com.alibaba.compileflow.engine.core.semantic.plan.AwaitPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessCallPlan;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

/**
 * Claims and token-fences one bounded same-Run Process turn.
 *
 * @author yusu
 */
public final class DurableTurnWorker {
    private final DurableTurnFaultDiagnostics faultDiagnostics = new DurableTurnFaultDiagnostics();
    private final DurableTurnStore store;
    private final DurableTurnEmissionSource emissionSource;
    private final DurableProcessRuntimeManager processes;
    private final DurableActionInvoker actions;
    private final DurableWaitDescriptionProvider waits;
    private final WaitTokenIssuer tokens;
    private final DurableTurnWorkerOptions options;
    private final DurableLeaseRenewer leases;
    private final DurableRuntimeMetrics metrics;
    private final DurableKernelJsonCodec json = new DurableKernelJsonCodec();
    private final RunContinuationCodec continuations = new RunContinuationCodec();

    public DurableTurnWorker(DurableTurnStore store, DurableProcessRuntimeManager processes,
            DurableActionInvoker actions, DurableWaitDescriptionProvider waits, WaitTokenIssuer tokens,
            DurableTurnWorkerOptions options, DurableLeaseRenewer leases) {
        this(store, processes, actions, waits, tokens, options, leases, new DurableRuntimeMetrics());
    }

    public DurableTurnWorker(DurableTurnStore store, DurableProcessRuntimeManager processes,
            DurableActionInvoker actions, DurableWaitDescriptionProvider waits, WaitTokenIssuer tokens,
            DurableTurnWorkerOptions options, DurableLeaseRenewer leases, DurableRuntimeMetrics metrics) {
        this(store, processes, actions, waits, tokens, options, leases, metrics, null);
    }

    public DurableTurnWorker(DurableTurnStore store, DurableProcessRuntimeManager processes,
            DurableActionInvoker actions, DurableWaitDescriptionProvider waits, WaitTokenIssuer tokens,
            DurableTurnWorkerOptions options, DurableLeaseRenewer leases, DurableRuntimeMetrics metrics,
            DurableTurnEmissionSource emissionSource) {
        this.emissionSource = emissionSource;
        this.store = Objects.requireNonNull(store, "store");
        this.processes = Objects.requireNonNull(processes, "processes");
        this.actions = Objects.requireNonNull(actions, "actions");
        this.waits = Objects.requireNonNull(waits, "waits");
        this.tokens = Objects.requireNonNull(tokens, "tokens");
        this.options = Objects.requireNonNull(options, "options");
        this.leases = Objects.requireNonNull(leases, "leases");
        this.metrics = Objects.requireNonNull(metrics, "metrics");
    }

    public boolean runOnce() {
        return runOnce(() -> {});
    }

    // Coordinator-only notification: the execution slot is reserved before this claim.
    boolean runOnce(Runnable onClaimed) {
        Optional<DurableStore.RunClaim> claimed = store.claimRun(
                new DurableStore.RunClaimRequest(options.workerId(), leases.leaseDuration(), options.claimSelector()));
        if (claimed.isEmpty()) {
            return false;
        }
        metrics.record(Operation.TURN, Outcome.CLAIMED);
        DurableStore.RunClaim claim = claimed.orElseThrow();
        DurableLeaseRenewer.Handle heartbeat = leases.trackRun(claim.lease());
        String phase = "commit-termination";
        boolean interrupted = false;
        try {
            onClaimed.run();
            if (claim.terminationRequested()) {
                if (claim.boundedTermination()) {
                    phase = "decode-continuation";
                    continuations.decode(claim.continuation().payload(), claim.rootProcess().processId(),
                            this::loadValueSerializer);
                }
                phase = "commit-termination";
                record(store.commitRunTermination(claim.lease()), Outcome.SUCCESS);
                return true;
            }
            Map<UUID, DurableProcessRuntime> turnPrograms = new LinkedHashMap<>();
            phase = "decode-continuation";
            RunContinuation continuation = continuations.decode(claim.continuation().payload(), claim
                .rootProcess()
                .processId(), processId -> loadTurnProgram(turnPrograms, processId).valueSerializer());
            phase = "confirm-lease";
            if (!leases.confirmRun(claim.lease())) {
                metrics.record(Operation.TURN, Outcome.LEASE_LOST);
                return true;
            }
            phase = "execute-turn";
            record(executeTurn(claim, continuation, turnPrograms), Outcome.SUCCESS);
        } catch (RuntimeUnavailableException unavailable) {
            record(store.releaseRunAfterCapabilityLoss(claim.lease(), options.turnFaultBackoff()),
                    Outcome.READINESS_BACKOFF);
            faultDiagnostics.recordUnavailable(claim.lease().runId(), unavailable.processId, phase,
                    unavailable.getCause());
        } catch (Exception | LinkageError fault) {
            interrupted = fault instanceof InterruptedException;
            faultDiagnostics.record(claim.lease().runId(), claim.rootProcess().processId(), phase, fault);
            metrics.record(Operation.TURN, Outcome.FAULT);
            RunRetryCode code = classifyTurnFault(phase, fault);
            if (!store.releaseRunAfterFault(claim.lease(), options.turnFaultBackoff(), code)) {
                metrics.record(Operation.TURN, Outcome.LEASE_LOST);
            }
        } finally {
            try {
                heartbeat.close();
            } finally {
                if (interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        }
        return true;
    }

    private static RunRetryCode classifyTurnFault(String phase, Throwable fault) {
        // Only proven structural faults and definitive Store rejections park the Run.
        if ("decode-continuation".equals(phase) && fault instanceof InvalidDurableStateException) {
            return RunRetryCode.CONTINUATION_INVALID;
        }
        if (fault instanceof OccurrenceResultInvalid) {
            return RunRetryCode.OCCURRENCE_RESULT_INVALID;
        }
        if (fault instanceof StoreTurnRejection rejected) {
            return rejected.code;
        }
        return RunRetryCode.TURN_EXECUTION_FAULT;
    }

    private boolean executeTurn(DurableStore.RunClaim claim, RunContinuation continuation,
            Map<UUID, DurableProcessRuntime> turnPrograms) throws Exception {
        Map<Long, List<DurableStore.OccurrenceResult>> storedResults =
                indexResults(claim.occurrenceResults(), continuation, turnPrograms);
        ProcessInvocation priority = null;
        if (atOccurrenceCapacity(continuation)) {
            // A claim can expose only a prefix of completed results. Resume the oldest offered
            // frontier before runnable peers, otherwise the next issue could exceed capacity.
            if (claim.occurrenceResults().isEmpty()) {
                // A previously runnable snapshot may already be full. Do not repeat emission
                // callbacks on this unchanged snapshot. The Store rechecks wakeups under lock.
                return submitTurn(claim.lease(),
                        new DurableStore.TurnCommit(List.of(), List.of(),
                                new DurableStore.WaitingTurn(claim.continuation())));
            }
            DurableStore.OccurrenceResult first = claim.occurrenceResults().get(0);
            ProcessInvocation owner = continuation.requireInvocation(first.processInvocationId());
            priority = owner.withContinuation(prioritize(owner.continuation(), new FrontierId(first.frontierId())));
        }
        List<DurableStore.OccurrenceKey> consumedResults = new ArrayList<>();
        PendingReturn pendingReturn = null;
        TurnBudget budget = new TurnBudget(options.turnMaxSteps(), options.maxActiveIterations());

        while (budget.hasRemainingSteps() || pendingReturn != null) {
            ProcessInvocation invocation = priority != null
                    ? priority
                    : selectInvocation(continuation, storedResults, pendingReturn, options.maxActiveIterations());
            priority = null;
            DurableProcessRuntime program = requireTurnProgram(turnPrograms, invocation.processId());
            List<DurableStore.OccurrenceResult> invocationResults =
                    storedResults.getOrDefault(invocation.invocationId(), List.of());
            List<OccurrenceResult> availableResults = availableResults(pendingReturn, invocationResults, program);
            DurableExecutionContext context = new DurableExecutionContext(program.machinePlan(), program.valueMappings(),
                    actions.withScriptPrograms(program.scriptPrograms()), waits, program.valueSerializer());
            final MachineTurnResult turn;
            try {
                turn = program.program().advance(invocation.continuation(), availableResults, budget, context);
            } catch (DurableValueSerializer.InvalidProcessCallValueException failure) {
                if (pendingReturn == null) {
                    throw failure;
                }
                return failProcessCall(claim, consumedResults, "INVALID_PROCESS_CALL_OUTPUT",
                        pendingReturn.result().completion().boundaryId(), failure);
            }
            pendingReturn = null;
            collectConsumedResults(turn, invocationResults, consumedResults);
            // A turn can resume another frontier or enter a child after consuming a stored result.
            Set<OccurrenceKey> consumedThisStep = Set.copyOf(turn.consumedOccurrences());
            storedResults.computeIfPresent(invocation.invocationId(), (ignored, remaining) -> remaining
                .stream()
                .filter(result -> !consumedThisStep.contains(occurrenceKey(result.occurrence())))
                .toList());

            FrontierStepResult outcome = turn.outcome();
            if (outcome instanceof FrontierStepResult.Completed completed) {
                if (invocation.invocationId() == 0) {
                    if (continuation.invocations().size() != 1) {
                        throw new IllegalStateException("Root Process completed with active Process calls");
                    }
                    final byte[] result;
                    try {
                        result = program.valueSerializer().encodeProcessResult(completed.output());
                    } catch (DurableEncodingLimitException limit) {
                        return commitTurn(claim, encodingFailure(consumedResults), null);
                    }
                    DurableStore.Envelope output = new DurableStore.Envelope(result);
                    return commitTurn(claim,
                            new DurableStore.TurnCommit(consumedResults, List.of(),
                                    new DurableStore.SucceededTurn(output)), completed.state());
                }
                ReturnAddress returnAddress =
                        Objects.requireNonNull(invocation.returnAddress(), "Non-root invocation has no return address");
                continuation = continuation.remove(invocation.invocationId());
                ProcessInvocation parent = continuation.requireInvocation(returnAddress.invocationId());
                parent = parent.withContinuation(prioritize(parent.continuation(), returnAddress.frontierId()));
                continuation = continuation.replace(parent);
                pendingReturn = new PendingReturn(parent.invocationId(),
                        new OccurrenceResult(new OccurrenceKey(BoundaryKind.PROCESS_CALL,
                                        new UUID(0, invocation.invocationId())), returnAddress.frontierId(),
                                new BoundaryCompletion.ProcessReturned(invocation.invocationId(),
                                        returnAddress.elementId(), completed.output())));
                continue;
            }
            if (outcome instanceof FrontierStepResult.Failed failed) {
                return commitTurn(claim,
                        new DurableStore.TurnCommit(consumedResults, List.of(),
                                new DurableStore.FailedTurn(failed.code(), failed.message())), null);
            }

            ProcessInvocation advanced = invocation.withContinuation(Objects.requireNonNull(turn.continuation(),
                    "Non-terminal turn omitted its continuation"));
            if (outcome instanceof FrontierStepResult.ProcessCallRequested requested) {
                if (continuation.invocations().size() >= RunContinuation.MAX_INVOCATIONS) {
                    return commitTurn(claim,
                            new DurableStore.TurnCommit(consumedResults, List.of(),
                                    new DurableStore.FailedTurn("PROCESS_INVOCATION_LIMIT_EXCEEDED",
                                            "Run exceeds the maximum of " + RunContinuation.MAX_INVOCATIONS + " active Process invocations")),
                            null);
                }
                ProcessCallRequest call = requested.request();
                UUID calledProcessId = continuation.requireProcessCallTarget(invocation.processId(), call.elementId());
                DurableProcessRuntime calledProgram = turnPrograms.get(calledProcessId);
                if (calledProgram == null) {
                    calledProgram = loadTurnProgram(turnPrograms, calledProcessId);
                    // Preparing a newly entered child can outlive the ownership confirmed at turn entry.
                    if (!leases.confirmRun(claim.lease())) {
                        return false;
                    }
                }
                var operation = program.machinePlan().semanticPlan().requireNode(call.elementId()).operation();
                if (!(operation instanceof ProcessCallPlan processCall)) {
                    throw new IllegalStateException("Requested boundary is not a Process call: " + call.elementId());
                }
                final Map<String, Object> input;
                try {
                    input = calledProgram.valueSerializer().normalizeProcessCallInput(processCall, call.input());
                } catch (DurableValueSerializer.InvalidProcessCallValueException failure) {
                    return failProcessCall(claim, consumedResults, "INVALID_PROCESS_CALL_INPUT", call.elementId(),
                            failure);
                }
                continuation = continuation.call(advanced, calledProcessId, ContinuationSnapshot.start(input),
                        turn.frontierId(), call.elementId());
                continue;
            }
            continuation = continuation.advance(advanced);
            if (outcome instanceof FrontierStepResult.Advanced) {
                // Parking at a join can consume the last ready result while a sibling still waits.
                if (storedResults.values().stream().allMatch(List::isEmpty)
                        && !continuation.hasRunnableInvocation(options.maxActiveIterations())) {
                    return commitContinuation(claim, continuation, consumedResults, turnPrograms);
                }
                continue;
            }
            if (outcome instanceof FrontierStepResult.Yielded) {
                return commitContinuation(claim, continuation, consumedResults, turnPrograms);
            }
            return commitBoundary(claim, continuation, consumedResults, invocation, program, turn, turnPrograms);
        }
        return commitContinuation(claim, continuation, consumedResults, turnPrograms);
    }

    private boolean failProcessCall(DurableStore.RunClaim claim, List<DurableStore.OccurrenceKey> consumedResults,
            String code, String elementId, DurableValueSerializer.InvalidProcessCallValueException failure) {
        String message = "Process call '" + elementId + "': " + failure.getMessage();
        return commitTurn(claim,
                new DurableStore.TurnCommit(consumedResults, List.of(),
                        new DurableStore.FailedTurn(code, UnicodeText.truncateCodePoints(message, 2048))), null);
    }

    private boolean commitTurn(DurableStore.RunClaim claim, DurableStore.TurnCommit commit,
            Map<String, Object> completedRootState) {
        DurableStore.TurnCommit prepared = withEmissions(claim, commit, completedRootState);
        try {
            return submitTurn(claim.lease(), prepared);
        } catch (DurableScheduleTime.InvalidValueException invalid) {
            // A relative schedule is materialized only under the Store's Run lock. Its failed
            // transaction has rolled back; commit a deterministic failure under the same lease.
            DurableStore.TurnCommit failed = new DurableStore.TurnCommit(commit.consumedOccurrences(), List.of(),
                    new DurableStore.FailedTurn(DurableScheduleTime.FAILURE_CODE, invalid.getMessage()));
            return submitTurn(claim.lease(), withEmissions(claim, failed, null));
        }
    }

    // Only the actual Store submission is authoritative about rejection. Host callbacks
    // can throw the same public SPI exception, but cannot classify a Store decision.
    private boolean submitTurn(DurableStore.RunLease lease, DurableStore.TurnCommit commit) {
        try {
            return store.commitTurn(lease, commit);
        } catch (DurableTurnStore.TurnRejectedException rejected) {
            throw new StoreTurnRejection(rejected);
        }
    }

    private DurableStore.TurnCommit withEmissions(DurableStore.RunClaim claim, DurableStore.TurnCommit commit,
            Map<String, Object> completedRootState) {
        if (emissionSource == null) {
            return commit;
        }
        Function<UUID, DurableValueSerializer> resolver = processes::loadValueSerializer;
        UUID rootProcessId = claim.rootProcess().processId();
        RunContinuation previous = continuations.decode(claim.continuation().payload(), rootProcessId, resolver);
        DurableStore.Envelope next = commit.state() instanceof DurableStore.RunnableTurn runnable
                ? runnable.continuation()
                : commit.state() instanceof DurableStore.WaitingTurn waiting ? waiting.continuation() : null;
        List<Map<String, Object>> oldRoots =
                previous
            .requireInvocation(0)
            .continuation()
            .frontiers()
            .stream()
            .map(FrontierSnapshot::variables)
            .toList();
        List<Map<String, Object>> newRoots = completedRootState != null
                ? List.of(completedRootState)
                : next == null
                ? oldRoots
                : continuations
            .decode(next.payload(), rootProcessId, resolver)
            .requireInvocation(0)
            .continuation()
            .frontiers()
            .stream()
            .map(FrontierSnapshot::variables)
            .toList();
        Map<String, Object> output = commit.state() instanceof DurableStore.SucceededTurn succeeded
                ? resolver.apply(rootProcessId).decodeProcessResult(succeeded.result().payload())
                : Map.of();
        List<DurableStore.Emission> emissions = emissionSource.deriveEmissions(claim.lease().runId(),
                claim.rootProcess().processId(), oldRoots, newRoots, output);
        boolean sealEmissions = commit.sealEmissions()
                || emissionSource.shouldSealEmissions(claim.lease().runId(), claim.rootProcess().processId(), oldRoots,
                        newRoots, output);
        return new DurableStore.TurnCommit(commit.consumedOccurrences(), commit.issuedOccurrences(), commit.state(),
                emissions, sealEmissions);
    }

    private ProcessInvocation selectInvocation(RunContinuation continuation,
            Map<Long, List<DurableStore.OccurrenceResult>> storedResults, PendingReturn pendingReturn,
            int maxActiveIterations) {
        if (pendingReturn != null) {
            return continuation.requireInvocation(pendingReturn.targetInvocationId());
        }
        for (ProcessInvocation invocation : continuation.invocations()) {
            if (!storedResults.getOrDefault(invocation.invocationId(), List.of()).isEmpty()
                    || invocation.continuation().hasRunnableFrontier(maxActiveIterations)) {
                return invocation;
            }
        }
        throw new IllegalArgumentException("Run continuation has no executable Process invocation");
    }

    private OccurrenceResult occurrenceResult(DurableStore.OccurrenceResult result, DurableProcessRuntime program) {
        OccurrenceKey occurrence = occurrenceKey(result.occurrence());
        if (result instanceof DurableStore.WaitResult wait) {
            BoundaryCompletion completion = wait.outcome() == WaitOutcome.TIMED_OUT
                    ? new BoundaryCompletion.WaitTimedOut(wait.occurrenceSequence(), wait.elementId(), wait.deadline(),
                            wait.resolvedAt())
                    : new BoundaryCompletion.WaitCompleted(wait.occurrenceSequence(), wait.elementId(), wait.event(),
                            program.valueSerializer().decodeWaitPayload(wait.elementId(), wait.result().payload()),
                            wait.resolvedAt());
            return new OccurrenceResult(occurrence, new FrontierId(wait.frontierId()), completion);
        }
        if (result instanceof DurableStore.TimerResult timer) {
            return new OccurrenceResult(occurrence, new FrontierId(timer.frontierId()),
                    new BoundaryCompletion.TimerFired(timer.occurrenceSequence(), timer.elementId(), timer.scheduledAt(),
                            timer.dueAt(), timer.resolvedAt()));
        }
        if (result instanceof DurableStore.EffectResult effect) {
            Map<String, Object> output =
                    program.valueSerializer().decodeEffectOutput(effect.elementId(), effect.result().payload());
            return new OccurrenceResult(occurrence, new FrontierId(effect.frontierId()),
                    new BoundaryCompletion.EffectSucceeded(effect.occurrenceSequence(), effect.elementId(), output));
        }
        throw new IllegalArgumentException("Unsupported occurrence result: " + result.getClass().getName());
    }

    private List<OccurrenceResult> availableResults(PendingReturn pendingReturn,
            List<DurableStore.OccurrenceResult> storedResults, DurableProcessRuntime program) {
        if (pendingReturn != null) {
            return List.of(pendingReturn.result());
        }
        try {
            return storedResults
                .stream()
                .map(result -> occurrenceResult(result, program))
                .toList();
        } catch (InvalidDurableStateException invalid) {
            // Only structural faults while restoring committed results establish damaged persisted facts.
            // Application callbacks and value construction failures retain ordinary fault backoff.
            throw new OccurrenceResultInvalid(invalid);
        }
    }

    private boolean commitBoundary(DurableStore.RunClaim claim, RunContinuation continuation,
            List<DurableStore.OccurrenceKey> consumedResults, ProcessInvocation invocation,
            DurableProcessRuntime program, MachineTurnResult turn, Map<UUID, DurableProcessRuntime> turnPrograms) {
        DurableStore.TurnState state = continuationTurn(continuation, turnPrograms);
        DurableStore.TurnCommit commit = state instanceof DurableStore.FailedTurn
                ? new DurableStore.TurnCommit(consumedResults, List.of(), state)
                : boundaryCommit(claim, invocation, program, turn, consumedResults, state);
        return commitTurn(claim, commit, null);
    }

    private DurableStore.TurnCommit boundaryCommit(DurableStore.RunClaim claim, ProcessInvocation invocation,
            DurableProcessRuntime program, MachineTurnResult turn, List<DurableStore.OccurrenceKey> consumedResults,
            DurableStore.TurnState state) {
        long occurrenceSequence = claim.occurrenceSequence() + 1;
        FrontierStepResult outcome = turn.outcome();
        if (outcome instanceof FrontierStepResult.Waiting waiting) {
            return waitCommit(claim, invocation, turn, occurrenceSequence, waiting.waitRequest(), consumedResults, state);
        }
        if (outcome instanceof FrontierStepResult.TimerWaiting waiting) {
            TimerRequest timer = waiting.timerRequest();
            DurableStore.TimerCommit issued = new DurableStore.TimerCommit(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.TIMER,
                            UUID.randomUUID()), occurrenceSequence, invocation.processId(), invocation.invocationId(),
                    turn.frontierId().value(), timer.boundaryId(),
                    timer.scheduleKind() == TimerRequest.ScheduleKind.AFTER ? timer.duration() : null,
                    timer.scheduleKind() == TimerRequest.ScheduleKind.AT ? timer.wakeAt() : null);
            return new DurableStore.TurnCommit(consumedResults, List.of(issued), state);
        }
        if (outcome instanceof FrontierStepResult.EffectWaiting waiting) {
            EffectRequest effect = waiting.effectRequest();
            final byte[] input;
            try {
                input = program.valueSerializer().encodeEffectInput(effect.elementId(), effect.input());
            } catch (DurableEncodingLimitException limit) {
                return encodingFailure(consumedResults);
            }
            DurableStore.EffectCommit issued = new DurableStore.EffectCommit(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.EFFECT,
                            UUID.randomUUID()), occurrenceSequence, invocation.processId(), invocation.invocationId(),
                    turn.frontierId().value(), effect.elementId(), effect.recoveryPlan(),
                    new DurableStore.Envelope(input));
            return new DurableStore.TurnCommit(consumedResults, List.of(issued), state);
        }
        throw new IllegalStateException("Unsupported Process boundary outcome: " + outcome.getClass().getName());
    }

    private DurableStore.TurnCommit waitCommit(DurableStore.RunClaim claim, ProcessInvocation invocation,
            MachineTurnResult turn, long occurrenceSequence, WaitRequest wait,
            List<DurableStore.OccurrenceKey> consumedResults, DurableStore.TurnState state) {
        WaitTokenIssuer.IssuedWaitToken token = tokens.issue();
        UUID waitId = UUID.randomUUID();
        LinkedHashMap<String, Object> event = new LinkedHashMap<>();
        event.put("waitId", waitId.toString());
        event.put("runId", claim.lease().runId().value());
        event.put("occurrenceSequence", occurrenceSequence);
        event.put("elementId", wait.boundaryId());
        event.put("event", wait.event());
        event.put("waitToken", token.value());
        event.put("attributes", wait.attributes());
        Map<String, Object> payload = DurablePayload.immutablePayload(event, "Wait notification");
        final byte[] notification;
        try {
            notification = json.encode(payload);
        } catch (DurableEncodingLimitException limit) {
            return encodingFailure(consumedResults);
        }
        DurableStore.WaitCommit issued = new DurableStore.WaitCommit(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.WAIT,
                        waitId), occurrenceSequence, invocation.processId(), invocation.invocationId(),
                turn.frontierId().value(), wait.boundaryId(), wait.event(), token.digest(), wait.deadlineAfter(),
                wait.deadlineAt(), new DurableStore.Envelope(notification));
        return new DurableStore.TurnCommit(consumedResults, List.of(issued), state);
    }

    private boolean commitContinuation(DurableStore.RunClaim claim, RunContinuation continuation,
            List<DurableStore.OccurrenceKey> consumedResults, Map<UUID, DurableProcessRuntime> turnPrograms) {
        return commitTurn(claim,
                new DurableStore.TurnCommit(consumedResults, List.of(), continuationTurn(continuation, turnPrograms)),
                null);
    }

    private DurableStore.TurnState continuationTurn(RunContinuation continuation,
            Map<UUID, DurableProcessRuntime> turnPrograms) {
        final byte[] payload;
        try {
            payload = continuations.encode(continuation, processId -> requireTurnProgram(turnPrograms, processId)
                .valueSerializer());
        } catch (DurableEncodingLimitException limit) {
            return encodingFailureState();
        }
        DurableStore.Envelope encoded = new DurableStore.Envelope(payload);
        return !atOccurrenceCapacity(continuation) && continuation.hasRunnableInvocation(options.maxActiveIterations())
                ? new DurableStore.RunnableTurn(encoded)
                : new DurableStore.WaitingTurn(encoded);
    }

    private static boolean atOccurrenceCapacity(RunContinuation continuation) {
        // Avoid a second traversal for Runs whose frontiers cannot possibly reach the bound.
        return continuation.invocations().size() * ContinuationSnapshot.MAX_FRONTIERS >= DurableStore.MAX_OUTSTANDING_OCCURRENCES
                && continuation.outstandingOccurrenceCount() >= DurableStore.MAX_OUTSTANDING_OCCURRENCES;
    }

    private static DurableStore.TurnCommit encodingFailure(List<DurableStore.OccurrenceKey> consumedResults) {
        return new DurableStore.TurnCommit(consumedResults, List.of(), encodingFailureState());
    }

    private static DurableStore.FailedTurn encodingFailureState() {
        return new DurableStore.FailedTurn(DurableEncodingLimitException.FAILURE_CODE,
                DurableEncodingLimitException.FAILURE_MESSAGE);
    }

    private DurableValueSerializer loadValueSerializer(UUID processId) {
        try {
            return processes.loadValueSerializer(processId);
        } catch (RuntimeException | LinkageError unavailable) {
            if (unavailable instanceof DurableProcessException failure
                    && failure.getErrorCode() == DurableErrorCode.STORE_UNAVAILABLE) {
                throw failure;
            }
            throw new RuntimeUnavailableException(processId, unavailable);
        }
    }

    private DurableProcessRuntime loadTurnProgram(Map<UUID, DurableProcessRuntime> turnPrograms, UUID processId) {
        return turnPrograms.computeIfAbsent(processId, requested -> {
            try {
                return processes.loadRuntime(requested);
            } catch (RuntimeException | LinkageError unavailable) {
                if (unavailable instanceof DurableProcessException failure
                        && failure.getErrorCode() == DurableErrorCode.STORE_UNAVAILABLE) {
                    throw failure;
                }
                throw new RuntimeUnavailableException(requested, unavailable);
            }
        });
    }

    private static DurableProcessRuntime requireTurnProgram(Map<UUID, DurableProcessRuntime> turnPrograms,
            UUID processId) {
        DurableProcessRuntime program = turnPrograms.get(processId);
        if (program == null) {
            throw new IllegalStateException("Loaded Process is unavailable for the current turn: " + processId);
        }
        return program;
    }

    private static ContinuationSnapshot prioritize(ContinuationSnapshot continuation, FrontierId frontierId) {
        List<FrontierSnapshot> ordered = new ArrayList<>(continuation.frontiers().size());
        FrontierSnapshot target = null;
        for (FrontierSnapshot frontier : continuation.frontiers()) {
            if (frontier.frontierId().equals(frontierId)) {
                target = frontier;
            } else {
                ordered.add(frontier);
            }
        }
        if (target == null) {
            throw new IllegalArgumentException("Process return targets an unknown parent frontier");
        }
        ordered.add(0, target);
        return new ContinuationSnapshot(ordered);
    }

    /**
     * Correlates every offered persisted result with the exact retained execution before advancing
     * any invocation. A result outside this continuation is not an absent or unresolved result.
     */
    private static Map<Long, List<DurableStore.OccurrenceResult>> indexResults(
            List<DurableStore.OccurrenceResult> results, RunContinuation continuation,
            Map<UUID, DurableProcessRuntime> turnPrograms) {
        Map<Long, List<DurableStore.OccurrenceResult>> indexed = new HashMap<>();
        for (DurableStore.OccurrenceResult result : results) {
            ProcessInvocation invocation = continuation
                .invocations()
                .stream()
                .filter(candidate -> candidate.invocationId() == result.processInvocationId())
                .findFirst()
                .orElseThrow(() -> new OccurrenceResultInvalid("Occurrence result targets an absent Process invocation"));
            if (!invocation.processId().equals(result.processId())) {
                throw new OccurrenceResultInvalid("Occurrence result targets a different Process invocation");
            }
            FrontierSnapshot frontier = invocation
                .continuation()
                .frontiers()
                .stream()
                .filter(candidate -> candidate.frontierId().value().equals(result.frontierId()))
                .findFirst()
                .orElseThrow(() -> new OccurrenceResultInvalid("Occurrence result targets an absent frontier"));
            if (!frontier.resumePoint().isAfterElement()
                    || !result.elementId().equals(frontier.resumePoint().elementId())) {
                throw new OccurrenceResultInvalid("Occurrence result does not match its frontier's resume point");
            }
            DurableProcessRuntime program = requireTurnProgram(turnPrograms, invocation.processId());
            ResumeDescriptor resume = program.machinePlan().requireResume(frontier.resumePoint().key());
            if (resume.boundaryKind() != occurrenceKey(result.occurrence()).kind()) {
                throw new OccurrenceResultInvalid("Occurrence result kind does not match its resume point");
            }
            if (result instanceof DurableStore.WaitResult wait) {
                AwaitPlan await =
                        (AwaitPlan) program.machinePlan().semanticPlan().requireNode(wait.elementId()).operation();
                if (wait.outcome() == WaitOutcome.TIMED_OUT && !await.hasDeadline()) {
                    throw new OccurrenceResultInvalid("Wait timeout does not match an unbounded Wait");
                }
                if (wait.outcome() == WaitOutcome.COMPLETED && await.event() != null
                        && !await.event().equals(wait.event())) {
                    throw new OccurrenceResultInvalid("Wait event does not match its resume point");
                }
            }
            List<DurableStore.OccurrenceResult> offered =
                    indexed.computeIfAbsent(invocation.invocationId(), ignored -> new ArrayList<>());
            if (offered
                .stream()
                .anyMatch(previous -> previous.frontierId().equals(result.frontierId()))) {
                throw new OccurrenceResultInvalid("Multiple occurrence results target the same frontier");
            }
            offered.add(result);
        }
        return indexed;
    }

    static void collectConsumedResults(MachineTurnResult turn, List<DurableStore.OccurrenceResult> available,
            List<DurableStore.OccurrenceKey> consumed) {
        for (OccurrenceKey occurrence : turn.consumedOccurrences()) {
            if (occurrence.kind() == BoundaryKind.PROCESS_CALL) {
                continue;
            }
            DurableStore.OccurrenceKey matched = null;
            for (DurableStore.OccurrenceResult result : available) {
                if (!occurrence.equals(occurrenceKey(result.occurrence()))) {
                    continue;
                }
                if (matched != null) {
                    throw new IllegalStateException("Consumed occurrence resolved more than once: " + occurrence);
                }
                matched = result.occurrence();
            }
            if (matched == null) {
                throw new IllegalStateException("Consumed occurrence was not supplied by the Store: " + occurrence);
            }
            consumed.add(matched);
        }
    }

    private static OccurrenceKey occurrenceKey(DurableStore.OccurrenceKey occurrence) {
        BoundaryKind kind = switch (occurrence.kind()) {
            case WAIT -> BoundaryKind.WAIT;
            case TIMER -> BoundaryKind.TIMER;
            case EFFECT -> BoundaryKind.EFFECT;
        };
        return new OccurrenceKey(kind, occurrence.id());
    }

    private void record(boolean applied, Outcome outcome) {
        metrics.record(Operation.TURN, applied ? outcome : Outcome.LEASE_LOST);
    }

    private static final class OccurrenceResultInvalid extends RuntimeException {
        private static final long serialVersionUID = 1L;

        private OccurrenceResultInvalid(String message) {
            super(message);
        }

        private OccurrenceResultInvalid(InvalidDurableStateException cause) {
            super(cause);
        }
    }

    private static final class StoreTurnRejection extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final RunRetryCode code;

        private StoreTurnRejection(DurableTurnStore.TurnRejectedException cause) {
            super(cause);
            this.code = cause.code();
        }
    }

    private static final class RuntimeUnavailableException extends IllegalStateException {
        private static final long serialVersionUID = 1L;
        private final UUID processId;

        private RuntimeUnavailableException(UUID processId, Throwable cause) {
            super(cause);
            this.processId = processId;
        }
    }

    private record PendingReturn(long targetInvocationId, OccurrenceResult result) {}
}
