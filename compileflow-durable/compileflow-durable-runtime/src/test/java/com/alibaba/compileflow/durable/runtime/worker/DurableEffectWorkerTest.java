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

import com.alibaba.compileflow.durable.api.error.DurableErrorCode;
import com.alibaba.compileflow.durable.api.error.DurableProcessException;
import com.alibaba.compileflow.durable.api.effect.EffectRecoveryPlan;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThat;
import com.alibaba.compileflow.durable.api.effect.EffectReconcileOutcome;
import com.alibaba.compileflow.durable.api.effect.EffectReadinessCode;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.api.wait.WaitOutcome;
import com.alibaba.compileflow.durable.runtime.mapping.DurableValueMappings;
import com.alibaba.compileflow.durable.runtime.codec.DurableValueSerializer;
import com.alibaba.compileflow.durable.runtime.action.DurableActionInvoker;
import com.alibaba.compileflow.durable.runtime.process.DurableProcessIdentity;
import com.alibaba.compileflow.durable.runtime.process.DurableProcessRuntimeManager;
import com.alibaba.compileflow.durable.runtime.program.DurableCompilerTestSupport;
import com.alibaba.compileflow.durable.runtime.program.DurableInterpretedProgramCompiler;
import com.alibaba.compileflow.durable.runtime.program.DurableJavaProgramCompiler;
import com.alibaba.compileflow.durable.runtime.machine.DurableMachinePlan;
import com.alibaba.compileflow.durable.runtime.observability.DurableRuntimeMetrics;
import com.alibaba.compileflow.durable.runtime.observability.DurableRuntimeMetrics.Operation;
import com.alibaba.compileflow.durable.runtime.observability.DurableRuntimeMetrics.Outcome;
import com.alibaba.compileflow.durable.runtime.process.InMemoryDurableProcessRuntimeCache;
import com.alibaba.compileflow.durable.runtime.process.DurableProcessRuntime;
import com.alibaba.compileflow.durable.spi.admission.DurableVersionDefinitionSource;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.durable.spi.store.EffectFailureDiagnostic;
import com.alibaba.compileflow.engine.ProcessDefinitionDigest;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.config.JavaDiagnosticsConfig;
import com.alibaba.compileflow.engine.config.ProcessDefinitionConfig;
import com.alibaba.compileflow.engine.core.source.FlowSource;
import com.alibaba.compileflow.engine.core.semantic.plan.ActionInvocation;
import com.alibaba.compileflow.engine.core.semantic.plan.ActionPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.ReconcilePlan;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessSemanticPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.EffectPolicyPlan;
import com.alibaba.compileflow.engine.core.runtime.script.ScriptExecutorRegistry;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import com.alibaba.compileflow.engine.spi.script.ScriptException;
import com.alibaba.compileflow.engine.tbbpm.parser.TbbpmXmlParser;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentMatchers;
import org.mockito.Mockito;

public class DurableEffectWorkerTest {
    private static final ProcessRef.Version PROCESS = ProcessRef.version("test", "effect.worker", "v1");
    private static final ProcessRunId RUN_ID = new ProcessRunId("3ef19fe9-65b7-443f-818f-8a61e1b70cd7");
    private static final Instant CREATED_AT = Instant.parse("2026-08-13T00:00:00Z");
    private static final Duration LEASE_DURATION = Duration.ofHours(1);
    private static final Duration READINESS_BACKOFF = Duration.ofSeconds(5);

    @BeforeEach
    void resetBusinessInvocationCounter() {
        WorkerActions.DISPATCH_CALLS.set(0);
        WorkerActions.CAPTURED_OUTCOME = null;
        WorkerActions.INVOCATION = null;
        assertThat(EffectInvocation.current()).isEmpty();
    }

    @Test
    void returnsFalseWhenTheRequestedOperationHasNoWork() {
        CapturingStore store = new CapturingStore(null);

        assertThat(run(store, new InMemoryDurableProcessRuntimeCache())).isFalse();
        assertThat(store.claimOperations).containsExactly(DurableStore.EffectOperation.DISPATCH);
        assertThat(store.transition).isNull();
    }

    @Test
    void claimsOnlyTheRequestedOperationWithoutFallback() {
        CapturingStore store = new CapturingStore(null);
        DurableActionInvoker actions = new DurableActionInvoker(ProcessComponentResolver.disabled(),
                ScriptExecutorRegistry.from(List.of()), getClass().getClassLoader());
        try (DurableLeaseRenewer renewer = new DurableLeaseRenewer(store.proxy(), LEASE_DURATION)) {
            DurableEffectWorker worker = new DurableEffectWorker(store.proxy(),
                    processes(store, new InMemoryDurableProcessRuntimeCache()), actions,
                    new DurableEffectWorkerOptions("effect-worker", READINESS_BACKOFF), renewer);

            assertThat(worker.runOnce(DurableStore.EffectOperation.RECONCILE)).isFalse();
            assertThat(worker.runOnce(DurableStore.EffectOperation.RECONCILE)).isFalse();
            assertThat(worker.runOnce(DurableStore.EffectOperation.DISPATCH)).isFalse();
        }

        assertThat(store.claimOperations)
            .containsExactly(DurableStore.EffectOperation.RECONCILE, DurableStore.EffectOperation.RECONCILE,
                    DurableStore.EffectOperation.DISPATCH);
    }

    @Test
    void exposesOnlyTheRealAdmittedClaimAndClearsItBeforeReturning() throws Exception {
        DurableProcessRuntime program = loadProgram("captureInvocation", "");
        var claim = claim(program, DurableStore.EffectOperation.DISPATCH, 2, 0);
        CapturingStore store = new CapturingStore(claim);
        Instant before = Instant.now();
        assertThat(run(store, cache(program))).isTrue();
        var captured = WorkerActions.INVOCATION;
        assertThat(captured).isNotNull();
        assertThat(captured.runId()).isEqualTo(claim.runId().value());
        assertThat(captured.effectId()).isEqualTo(claim.lease().effectId().toString());
        assertThat(captured.operation()).isEqualTo("DISPATCH");
        assertThat(captured.dispatchAttemptNo()).isEqualTo(2);
        assertThat(captured.claimAuthorityTime()).isEqualTo(claim.authorityTime());
        assertThat(captured.leaseUntilAtClaim()).isEqualTo(claim.leaseUntil());
        assertThat(captured.leaseTokenFingerprint())
            .isEqualTo(HexFormat
                .of()
                .formatHex(MessageDigest
                    .getInstance("SHA-256")
                    .digest(claim.lease().token().toString().getBytes(StandardCharsets.UTF_8))));
        assertThat(captured.observedBeginInvocationAcceptedAt())
            .isBetween(before.truncatedTo(ChronoUnit.MICROS), Instant.now());
        assertThat(EffectInvocation.current()).isEmpty();
        assertThat(store.transition).isEqualTo(Transition.COMPLETED);
    }

    @Test
    void frozenWaitOutcomeInputSurvivesEffectRetries() {
        var program = waitOutcomeProgram();
        for (WaitOutcome outcome : WaitOutcome.values()) {
            var original = claim(program, program.processId(), DurableStore.EffectOperation.DISPATCH, 1, 0,
                    Map.of("waitOutcome", outcome));
            Map<String, Object> input = new LinkedHashMap<>(Map.of("waitOutcome", outcome));
            byte[] frozen = program.valueSerializer().encodeEffectInput("effect", input);
            input.put("waitOutcome", outcome == WaitOutcome.COMPLETED ? WaitOutcome.TIMED_OUT : WaitOutcome.COMPLETED);
            for (int attempt : List.of(1, 2)) {
                var lease = new DurableStore.EffectLease(RUN_ID, original.lease().effectId(), UUID.randomUUID());
                var replay = new DurableStore.EffectClaim(lease, RUN_ID, original.rootProcess(), original.processId(),
                        "root", "effect", DurableStore.EffectOperation.DISPATCH, attempt, 0,
                        new DurableStore.Envelope(frozen), original.recoveryPlan(), original.createdAt(), null,
                        original.authorityTime().plusSeconds(attempt), original.leaseUntil().plusSeconds(attempt));
                var store = new CapturingStore(replay);
                WorkerActions.INVOCATION = null;
                WorkerActions.CAPTURED_OUTCOME = null;
                assertThat(run(store, cache(program))).isTrue();
                assertThat(store.transition).isEqualTo(Transition.COMPLETED);
                assertThat(WorkerActions.CAPTURED_OUTCOME).isEqualTo(outcome);
                assertThat(WorkerActions.INVOCATION.dispatchAttemptNo()).isEqualTo(attempt);
                assertThat(EffectInvocation.current()).isEmpty();
            }
        }
    }

    private DurableProcessRuntime waitOutcomeProgram() {
        return compileProgramXml("""
                <bpm code="effect.worker">
                  <var name="outcome" dataType="%s" inOutType="inner"/>
                  <start id="start"><transition to="await"/></start>
                  <waitTask id="await" timeout="PT1S" outcomeVariable="outcome"><transition to="effect"/></waitTask>
                  <autoTask id="effect">
                    <action type="class" execution="effect" class="%s" method="captureWaitInvocation">
                      <input target="waitOutcome" dataType="%s" source="outcome"/>
                    </action><transition to="end"/>
                  </autoTask><end id="end"/>
                </bpm>
                """
                    .formatted(WaitOutcome.class.getName(), WorkerActions.class.getName(), WaitOutcome.class.getName()),
                "effect-worker-wait-outcome");
    }

    @Test
    void nativeAuthorityIsClearedAfterAnUncertainInvocation() {
        DurableProcessRuntime program = loadProgram("captureAndFail", "");
        CapturingStore store = new CapturingStore(claim(program, DurableStore.EffectOperation.DISPATCH, 1, 0));
        assertThat(run(store, cache(program))).isTrue();
        assertThat(WorkerActions.INVOCATION).isNotNull();
        assertThat(store.transition).isEqualTo(Transition.UNKNOWN);
        assertThat(EffectInvocation.current()).isEmpty();
    }

    @Test
    void refusedBeginInvocationNeverPublishesNativeAuthority() {
        DurableProcessRuntime program = loadProgram("captureInvocation", "");
        CapturingStore store = new CapturingStore(claim(program, DurableStore.EffectOperation.DISPATCH, 1, 0));
        store.invocationAllowed = false;
        assertThat(run(store, cache(program))).isTrue();
        assertThat(WorkerActions.INVOCATION).isNull();
        assertThat(EffectInvocation.current()).isEmpty();
        assertThat(store.transition).isNull();
    }

    @Test
    void dispatchAndReconcileBindByTargetWithReorderedPersistedFields() {
        var program = compileProgramXml("""
                <bpm code="effect.worker">
                  <start id="start"><transition to="effect"/></start>
                  <autoTask id="effect">
                    <action type="class" execution="effect" class="%1$s" method="send">
                      <input target="body" dataType="String" value="message"/>
                      <input target="to" dataType="String" value="recipient"/>
                      <effectPolicy recovery="reconcile" maxAttempts="2" maxReconcileAttempts="2" recoveryDelay="PT1S">
                        <reconcileAction type="class" class="%1$s" method="confirm">
                          <input source="body" target="content" dataType="String"/>
                          <input source="to" target="recipient" dataType="String"/>
                        </reconcileAction>
                      </effectPolicy>
                    </action><transition to="end"/>
                  </autoTask><end id="end"/>
                </bpm>
                """
                    .formatted(WorkerActions.class.getName()), "named-effect-inputs");
        var request = Map.<String, Object>of("to", "alice@example.org", "body", "Hello");
        for (var operation : List.of(DurableStore.EffectOperation.DISPATCH, DurableStore.EffectOperation.RECONCILE)) {
            var store = new CapturingStore(
                    claim(program, program.processId(), operation, 1,
                            operation == DurableStore.EffectOperation.RECONCILE ? 1 : 0, request));
            WorkerActions.MESSAGE = null;
            assertThat(run(store, cache(program))).isTrue();
            assertThat(store.transition).isEqualTo(Transition.COMPLETED);
            assertThat(WorkerActions.MESSAGE).containsExactly("alice@example.org", "Hello");
        }
    }

    @Test
    void successfulDispatchCompletesTheClaimedOccurrence() {
        DurableProcessRuntime program = loadProgram("dispatchSuccess", "");
        CapturingStore store = new CapturingStore(claim(program, DurableStore.EffectOperation.DISPATCH, 1, 0));

        assertThat(run(store, cache(program))).isTrue();
        assertThat(store.transition).isEqualTo(Transition.COMPLETED);
        assertThat(store.result.bytes()).isNotEmpty();
    }

    @Test
    void nullBoxedReturnForPrimitiveDeclarationRequiresReviewWithoutRedispatch() {
        DurableProcessRuntime program = compileProgramXml(mappedDefinition("nullInteger", "int", "java.lang.Integer", ""),
                "null-boxed-effect-result");
        CapturingStore store = new CapturingStore(claim(program, DurableStore.EffectOperation.DISPATCH, 1, 0));
        WorkerActions.DISPATCH_CALLS.set(0);
        WorkerActions.CAPTURED_OUTCOME = null;
        assertThat(run(store, cache(program))).isTrue();
        assertThat(WorkerActions.DISPATCH_CALLS).hasValue(1);
        assertThat(store.transition).isEqualTo(Transition.REVIEW_REQUIRED);
        assertThat(store.reason).isEqualTo("EFFECT_RESULT_ENCODING_FAILED");
        assertThat(store.completionEnvelopes).isEmpty();
    }

    @Test
    void returnedValueMappingFailureRequiresReviewWithoutRedispatch() {
        DurableProcessRuntime program =
                compileProgramXml(mappedDefinition("badDigits", "java.lang.String", "int", ""), "invalid-effect-result");
        CapturingStore store = new CapturingStore(claim(program, DurableStore.EffectOperation.DISPATCH, 1, 0));
        WorkerActions.DISPATCH_CALLS.set(0);
        WorkerActions.CAPTURED_OUTCOME = null;
        assertThat(run(store, cache(program))).isTrue();
        assertThat(store.transition).isEqualTo(Transition.REVIEW_REQUIRED);
        assertThat(store.reason).isEqualTo("EFFECT_RESULT_ENCODING_FAILED");
        assertThat(WorkerActions.DISPATCH_CALLS).hasValue(1);
        assertThat(store.completionEnvelopes).isEmpty();
    }

    @Test
    void confirmedReconcileResultMappingFailureRequiresReview() {
        DurableProcessRuntime program = compileProgramXml(mappedDefinition("digits", "java.lang.String", "int",
                        reconcilePolicy("reconcileBadDigits")), "invalid-reconcile-result");
        CapturingStore store = new CapturingStore(claim(program, DurableStore.EffectOperation.RECONCILE, 1, 1));
        assertThat(run(store, cache(program))).isTrue();
        assertThat(store.transition).isEqualTo(Transition.REVIEW_REQUIRED);
        assertThat(store.reason).isEqualTo("EFFECT_RESULT_ENCODING_FAILED");
    }

    @ParameterizedTest
    @CsvSource({"DISPATCH, ACCEPTED, RESULT_ACCEPTED", "DISPATCH, RETAINED, RESULT_RETAINED",
            "DISPATCH, DIFFERENT, RESULT_DIFFERENT", "DISPATCH, CONFLICT, RESULT_CONFLICT",
            "DISPATCH, REJECTED, RESULT_REJECTED", "RECONCILE, ACCEPTED, RESULT_ACCEPTED",
            "RECONCILE, RETAINED, RESULT_RETAINED", "RECONCILE, DIFFERENT, RESULT_DIFFERENT",
            "RECONCILE, CONFLICT, RESULT_CONFLICT", "RECONCILE, REJECTED, RESULT_REJECTED"})
    void resultEvidenceReceiptsRemainDistinctFromExecutionDecisions(DurableStore.EffectOperation operation,
            DurableStore.EffectResultReceipt receipt, Outcome expected) {
        DurableProcessRuntime program = compileProgramXml(mappedDefinition("countedResult", "java.lang.String",
                        "java.lang.String", reconcilePolicy("countedReconcileResult")), "result-receipt-metrics");
        CapturingStore store = new CapturingStore(
                claim(program, operation, 1, operation == DurableStore.EffectOperation.RECONCILE ? 1 : 0));
        store.resultReceipt = receipt;
        DurableRuntimeMetrics metrics = new DurableRuntimeMetrics();

        assertThat(run(store, cache(program), metrics)).isTrue();

        assertThat(WorkerActions.DISPATCH_CALLS).hasValue(1);
        assertThat(store.invocationBegins).containsExactly(store.claim.lease());
        assertThat(store.completionEnvelopes)
            .singleElement()
            .satisfies(envelope -> assertThat(program
                .valueSerializer()
                .decodeEffectOutput("effect", envelope.payload()))
                .containsEntry("result", "known-result"));
        assertThat(store.reason).isNull();
        assertThat(store.transition)
            .isEqualTo(receipt == DurableStore.EffectResultReceipt.ACCEPTED ? Transition.COMPLETED : null);
        Operation measured =
                operation == DurableStore.EffectOperation.DISPATCH
                ? Operation.EFFECT_DISPATCH
                : Operation.EFFECT_RECONCILE;
        for (Outcome outcome : Outcome.values()) {
            assertThat(metrics.count(measured, outcome))
                .as("%s / %s", receipt, outcome)
                .isEqualTo(outcome == Outcome.CLAIMED || outcome == expected ? 1L : 0L);
        }
        assertThat(EffectInvocation.current()).isEmpty();
    }

    @Test
    void completionRetryReusesFixedBytesAndInvokesBusinessCodeOnce() {
        DurableProcessRuntime program = loadProgram("countedDispatch", "");
        CapturingStore store = new CapturingStore(claim(program, DurableStore.EffectOperation.DISPATCH, 1, 0));
        store.completionFailures = 1;
        WorkerActions.DISPATCH_CALLS.set(0);
        WorkerActions.CAPTURED_OUTCOME = null;
        DurableRuntimeMetrics metrics = new DurableRuntimeMetrics();
        assertThat(run(store, cache(program), metrics)).isTrue();
        assertThat(store.transition).isEqualTo(Transition.COMPLETED);
        assertThat(WorkerActions.DISPATCH_CALLS).hasValue(1);
        assertThat(store.completionEnvelopes).hasSize(2);
        assertThat(store.completionEnvelopes.get(1)).isSameAs(store.completionEnvelopes.get(0));
        assertThat(metrics.count(Operation.EFFECT_DISPATCH, Outcome.RESULT_ACCEPTED)).isOne();
        assertThat(metrics.count(Operation.EFFECT_DISPATCH, Outcome.SUCCESS)).isZero();
    }

    @Test
    void completionFailureStopsAfterBoundedRetriesAtAnOperatorGate() {
        DurableProcessRuntime program = loadProgram("countedDispatch", "");
        CapturingStore store = new CapturingStore(claim(program, DurableStore.EffectOperation.DISPATCH, 1, 0));
        store.completionFailures = 100;
        WorkerActions.DISPATCH_CALLS.set(0);
        WorkerActions.CAPTURED_OUTCOME = null;
        assertThat(run(store, cache(program))).isTrue();
        assertThat(store.transition).isEqualTo(Transition.REVIEW_REQUIRED);
        assertThat(store.reason).isEqualTo("EFFECT_RESULT_COMMIT_FAILED");
        assertThat(WorkerActions.DISPATCH_CALLS).hasValue(1);
        assertThat(store.completionEnvelopes).hasSize(3);
        assertThat(store.completionEnvelopes)
            .allSatisfy(envelope -> assertThat(envelope).isSameAs(store.completionEnvelopes.get(0)));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void returnedCollectionErrorsRequireReviewWithoutRedispatch(boolean reconcile) {
        String listType = "java.util.List&lt;java.lang.Integer&gt;";
        DurableProcessRuntime program = compileProgramXml(mappedDefinition("unencodableIntegers", listType, listType,
                        reconcilePolicy("reconcileUnencodableIntegers")), "effect-result-collection-error");
        DurableStore.EffectOperation operation =
                reconcile ? DurableStore.EffectOperation.RECONCILE : DurableStore.EffectOperation.DISPATCH;
        CapturingStore store = new CapturingStore(claim(program, operation, 1, reconcile ? 1 : 0));
        DurableRuntimeMetrics metrics = new DurableRuntimeMetrics();

        assertThat(run(store, cache(program), metrics)).isTrue();

        assertThat(WorkerActions.DISPATCH_CALLS).hasValue(1);
        assertThat(store.transition).isEqualTo(Transition.REVIEW_REQUIRED);
        assertThat(store.reason).isEqualTo("EFFECT_RESULT_ENCODING_FAILED");
        assertThat(store.completionEnvelopes).isEmpty();
        assertThat(metrics.count(reconcile ? Operation.EFFECT_RECONCILE : Operation.EFFECT_DISPATCH,
                Outcome.REVIEW_REQUIRED))
            .isOne();
        assertThat(EffectInvocation.current()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void fatalOutputEncodingErrorsAfterACompletedInvocationPropagate(boolean virtualMachineFailure) {
        Error fatal = virtualMachineFailure ? new InternalError("simulated fatal codec error") : new ThreadDeath();
        DurableProcessRuntime loaded = loadProgram("countedDispatch", "");
        DurableValueSerializer serializer = Mockito.spy(loaded.valueSerializer());
        Mockito.doThrow(fatal).when(serializer).encodeEffectOutput(ArgumentMatchers.eq("effect"),
                ArgumentMatchers.anyMap());
        DurableProcessRuntime program = new DurableProcessRuntime(loaded.processId(), loaded.processCode(),
                loaded.modelType(), loaded.definitionDigest(), loaded.machinePlan(), loaded.program(), serializer,
                loaded.scriptPrograms(), loaded.valueMappings());
        CapturingStore store = new CapturingStore(claim(program, DurableStore.EffectOperation.DISPATCH, 1, 0));

        assertThatThrownBy(() -> run(store, cache(program))).isSameAs(fatal);

        assertThat(WorkerActions.DISPATCH_CALLS).hasValue(1);
        assertThat(store.transition).isNull();
        assertThat(store.completionEnvelopes).isEmpty();
        assertThat(EffectInvocation.current()).isEmpty();
    }

    @Test
    void outputEncodingFailureAfterACompletedInvocationRequiresReview() {
        DurableProcessRuntime loaded = loadProgram("countedDispatch", "");
        DurableValueSerializer serializer = Mockito.spy(loaded.valueSerializer());
        Mockito
            .doThrow(new IllegalArgumentException("unrepresentable result"))
            .when(serializer)
            .encodeEffectOutput(ArgumentMatchers.eq("effect"), ArgumentMatchers.anyMap());
        DurableProcessRuntime program = new DurableProcessRuntime(loaded.processId(), loaded.processCode(),
                loaded.modelType(), loaded.definitionDigest(), loaded.machinePlan(), loaded.program(), serializer,
                loaded.scriptPrograms(), loaded.valueMappings());
        CapturingStore store = new CapturingStore(claim(program, DurableStore.EffectOperation.DISPATCH, 1, 0));
        WorkerActions.DISPATCH_CALLS.set(0);
        WorkerActions.CAPTURED_OUTCOME = null;
        assertThat(run(store, cache(program))).isTrue();
        assertThat(store.transition).isEqualTo(Transition.REVIEW_REQUIRED);
        assertThat(store.reason).isEqualTo("EFFECT_RESULT_ENCODING_FAILED");
        assertThat(WorkerActions.DISPATCH_CALLS).hasValue(1);
        assertThat(store.completionEnvelopes).isEmpty();
    }

    @Test
    void rejectedEvidenceStopsCompletionRetriesWithoutReclassifyingTheKnownResult() {
        DurableProcessRuntime program = loadProgram("countedDispatch", "");
        CapturingStore store = new CapturingStore(claim(program, DurableStore.EffectOperation.DISPATCH, 1, 0), false);
        store.completionFailures = 1;
        WorkerActions.DISPATCH_CALLS.set(0);
        WorkerActions.CAPTURED_OUTCOME = null;
        DurableRuntimeMetrics metrics = new DurableRuntimeMetrics();
        assertThat(run(store, cache(program), metrics)).isTrue();
        assertThat(store.completionEnvelopes).hasSize(2);
        assertThat(store.transition).isEqualTo(Transition.COMPLETED);
        assertThat(metrics.count(Operation.EFFECT_DISPATCH, Outcome.RESULT_REJECTED)).isOne();
        assertThat(metrics.count(Operation.EFFECT_DISPATCH, Outcome.LEASE_LOST)).isZero();
        assertThat(metrics.count(Operation.EFFECT_DISPATCH, Outcome.UNKNOWN)).isZero();
        assertThat(WorkerActions.DISPATCH_CALLS).hasValue(1);
    }

    @Test
    void nonExecutionFactCommitFailureIsNotAnUncertainReconcilerInvocation() {
        DurableProcessRuntime program = loadProgram("dispatchFailure", reconcilePolicy("reconcileNotExecuted"));
        CapturingStore store = new CapturingStore(claim(program, DurableStore.EffectOperation.RECONCILE, 3, 1));
        store.confirmationFailure = true;
        assertThatThrownBy(() -> run(store, cache(program)))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("injected non-execution commit failure");
        assertThat(store.transition).isNull();
    }

    @Test
    void lostLeaseAfterStructuralPreparationNeverInvokesBusinessCode() {
        DurableProcessRuntime program = loadProgram("countedDispatch", "");
        CapturingStore store = new CapturingStore(claim(program, DurableStore.EffectOperation.DISPATCH, 1, 0));
        store.leaseCurrent = false;
        WorkerActions.DISPATCH_CALLS.set(0);
        WorkerActions.CAPTURED_OUTCOME = null;
        DurableRuntimeMetrics metrics = new DurableRuntimeMetrics();
        assertThat(run(store, cache(program), metrics)).isTrue();
        assertThat(WorkerActions.DISPATCH_CALLS).hasValue(0);
        assertThat(store.transition).isNull();
        assertThat(metrics.count(Operation.EFFECT_DISPATCH, Outcome.LEASE_LOST)).isOne();
    }

    @Test
    void adapterEvictionAfterReadinessStillChecksLeaseAfterRebinding() {
        DurableProcessRuntime program = loadProgram("countedDispatch", "");
        CapturingStore store = new CapturingStore(claim(program, DurableStore.EffectOperation.DISPATCH, 1, 0));
        WorkerActions.DISPATCH_CALLS.set(0);
        WorkerActions.CAPTURED_OUTCOME = null;
        DurableActionInvoker actions = Mockito.spy(
                new DurableActionInvoker(ProcessComponentResolver.disabled(), ScriptExecutorRegistry.from(List.of()),
                        getClass().getClassLoader()));
        Mockito.doReturn(actions).when(actions).withScriptPrograms(ArgumentMatchers.anyMap());
        Mockito.doReturn(actions).when(actions).withValueMappings(ArgumentMatchers.any());
        Mockito
            .doAnswer(invocation -> {
                boolean ready = (Boolean) invocation.callRealMethod();
                actions.clearJavaBindings();
                store.leaseCurrent = false;
                return ready;
            })
            .when(actions)
            .isStructurallyReady(ArgumentMatchers.any(ActionPlan.class));
        DurableRuntimeMetrics metrics = new DurableRuntimeMetrics();
        assertThat(run(store, cache(program), metrics, actions)).isTrue();
        assertThat(WorkerActions.DISPATCH_CALLS).hasValue(0);
        assertThat(store.transition).isNull();
        assertThat(metrics.count(Operation.EFFECT_DISPATCH, Outcome.LEASE_LOST)).isOne();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void invalidGenericMappingFailsDuringLoadBeforeAnyEffectInvocation(boolean interpreted) {
        DurableProcessRuntime valid = loadProgram("countedDispatch", "");
        String xml = mappedDefinition("integers", "java.util.List&lt;java.lang.Integer&gt;",
                "java.util.List&lt;java.lang.String&gt;", "");
        assertInvalidMappingReleasedBeforeInvocation(valid, xml, interpreted);
        String invalidInput = xml
            .replace("<start id=\"start\">",
                    "<var name=\"values\" dataType=\"java.util.List&lt;java.lang.Integer&gt;\" inOutType=\"param\"/><start id=\"start\">")
            .replace("<output target=\"result\" dataType=\"java.util.List&lt;java.lang.Integer&gt;\"/>",
                    "<input target=\"values\" source=\"values\" dataType=\"java.util.List&lt;java.lang.String&gt;\"/>");
        assertInvalidMappingReleasedBeforeInvocation(valid, invalidInput, interpreted);
    }

    private void assertInvalidMappingReleasedBeforeInvocation(DurableProcessRuntime valid, String xml,
            boolean interpreted) {
        byte[] bytes = xml.getBytes(StandardCharsets.UTF_8);
        String digest = ProcessDefinitionDigest.compute(ProcessModelType.TBBPM, PROCESS.code(), bytes);
        UUID processId = DurableProcessIdentity.fromDefinitionDigest(digest);
        CapturingStore store = new CapturingStore(claim(valid, processId, DurableStore.EffectOperation.DISPATCH, 1, 0));
        store.storedProcess = new DurableStore.StoredProcess(processId, PROCESS.code(), ProcessModelType.TBBPM, bytes,
                digest, CREATED_AT);
        store.interpreted = interpreted;
        assertThatThrownBy(() -> processes(store, new InMemoryDurableProcessRuntimeCache()).loadRuntime(processId))
            .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DurableErrorCode.UNSUPPORTED_PROCESS))
            .hasMessageContaining("runtime compilation failed");
        WorkerActions.DISPATCH_CALLS.set(0);
        WorkerActions.CAPTURED_OUTCOME = null;
        assertThat(run(store, new InMemoryDurableProcessRuntimeCache())).isTrue();
        assertThat(store.transition).isEqualTo(Transition.RELEASED);
        assertThat(store.readinessCode).isEqualTo(EffectReadinessCode.PROCESS_RUNTIME_NOT_READY);
        assertThat(WorkerActions.DISPATCH_CALLS).hasValue(0);
    }

    @Test
    void dispatchAndReconcileUsePreparedTypedOutputMappings() {
        for (String method : List.of("letter", "digits")) {
            String resultType = method.equals("letter") ? "char" : "java.lang.String";
            DurableProcessRuntime program = compileProgramXml(mappedDefinition(method, resultType,
                            method.equals("letter") ? "java.lang.Character" : "int", ""), method);
            CapturingStore store = new CapturingStore(claim(program, DurableStore.EffectOperation.DISPATCH, 1, 0));
            assertThat(run(store, cache(program))).isTrue();
            assertThat(store.transition).isEqualTo(Transition.COMPLETED);
            assertThat(program.valueSerializer().decodeEffectOutput("effect", store.result.payload()))
                .containsEntry("result", method.equals("letter") ? 'A' : (Object) 7);
        }
        String policy = "<effectPolicy recovery=\"reconcile\" maxAttempts=\"3\" maxReconcileAttempts=\"3\" recoveryDelay=\"PT1S\">"
                + "<reconcileAction type=\"class\" class=\"" + WorkerActions.class.getName()
                + "\" method=\"reconcileLetter\"/></effectPolicy>";
        DurableProcessRuntime reconciled =
                compileProgramXml(mappedDefinition("letter", "char", "java.lang.Character", policy), "reconcile-letter");
        CapturingStore store = new CapturingStore(claim(reconciled, DurableStore.EffectOperation.RECONCILE, 1, 1));
        assertThat(run(store, cache(reconciled))).isTrue();
        assertThat(store.transition).isEqualTo(Transition.COMPLETED);
        assertThat(reconciled.valueSerializer().decodeEffectOutput("effect", store.result.payload()))
            .containsEntry("result", 'A');
    }

    private String mappedDefinition(String method, String resultType, String targetType, String policy) {
        return "<bpm code=\"effect.worker\"><var name=\"result\" dataType=\"" + targetType
                + "\" inOutType=\"return\"/><start id=\"start\"><transition to=\"effect\"/></start>"
                + "<autoTask id=\"effect\"><action type=\"class\" execution=\"effect\" class=\""
                + WorkerActions.class.getName() + "\" method=\"" + method + "\"><output target=\"result\" dataType=\""
                + resultType + "\"/>" + policy + "</action><transition to=\"end\"/></autoTask><end id=\"end\"/></bpm>";
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void admittedInvocationFailureCarriesSafeCodeLocationsWithoutChangingUnknown(boolean reconcile) {
        String policy = "<effectPolicy recovery=\"reconcile\" maxAttempts=\"3\" maxReconcileAttempts=\"3\" recoveryDelay=\"PT1S\">"
                + "<reconcileAction type=\"class\" class=\"" + WorkerActions.class.getName()
                + "\" method=\"reconcileDiagnosticFailure\"/></effectPolicy>";
        DurableProcessRuntime program = loadProgram("dispatchDiagnosticFailure", policy);
        var operation = reconcile ? DurableStore.EffectOperation.RECONCILE : DurableStore.EffectOperation.DISPATCH;
        CapturingStore store = new CapturingStore(claim(program, operation, 1, reconcile ? 1 : 0));
        DurableRuntimeMetrics metrics = new DurableRuntimeMetrics();
        assertThat(run(store, cache(program), metrics)).isTrue();
        assertThat(store.transition).isEqualTo(Transition.UNKNOWN);
        assertThat(store.reason).isEqualTo(IllegalStateException.class.getName());
        assertThat(store.delay).isEqualTo(Duration.ofSeconds(1));
        assertThat(store.diagnostic.summary())
            .contains("java.sql.SQLException", "example.Admission.admit:42", "diagnosticFailure")
            .doesNotContain("private-sql", "private-payload", "secret-file");
        assertThat(WorkerActions.DISPATCH_CALLS).hasValue(1);
        assertThat(metrics.count(reconcile ? Operation.EFFECT_RECONCILE : Operation.EFFECT_DISPATCH, Outcome.UNKNOWN)).isOne();
        assertThat(store.completionEnvelopes).isEmpty();
        assertThat(EffectInvocation.current()).isEmpty();
    }

    @Test
    void anyPostInvocationFailureBecomesUnknown() {
        DurableProcessRuntime program = loadProgram("dispatchFailure", "");
        CapturingStore store = new CapturingStore(claim(program, DurableStore.EffectOperation.DISPATCH, 1, 0));

        assertThat(run(store, cache(program))).isTrue();
        assertThat(store.transition).isEqualTo(Transition.UNKNOWN);
        assertThat(store.delay).isZero();
        assertThat(store.reason).isEqualTo(IllegalStateException.class.getName());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void directInterruptionPreservesUnknownOutcomeAndThreadStatus(boolean reconcile) {
        DurableProcessRuntime program = loadProgram("dispatchInterrupted", reconcilePolicy("reconcileInterrupted"));
        var operation = reconcile ? DurableStore.EffectOperation.RECONCILE : DurableStore.EffectOperation.DISPATCH;
        CapturingStore store = new CapturingStore(claim(program, operation, 1, reconcile ? 1 : 0));
        assertThat(Thread.currentThread().isInterrupted()).isFalse();
        try {
            assertThat(run(store, cache(program))).isTrue();
            assertThat(store.transition).isEqualTo(Transition.UNKNOWN);
            assertThat(store.reason).isEqualTo(InterruptedException.class.getName());
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
            assertThat(store.completionEnvelopes).isEmpty();
            assertThat(EffectInvocation.current()).isEmpty();
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void historicalInterruptionDoesNotInterruptCurrentEffectWorker() {
        DurableProcessRuntime program = loadProgram("dispatchHistoricalInterruption", "");
        CapturingStore store = new CapturingStore(claim(program, DurableStore.EffectOperation.DISPATCH, 1, 0));
        assertThat(Thread.currentThread().isInterrupted()).isFalse();
        assertThat(run(store, cache(program))).isTrue();
        assertThat(Thread.currentThread().isInterrupted()).isFalse();
        assertThat(store.transition).isEqualTo(Transition.UNKNOWN);
        assertThat(store.reason).isEqualTo(IllegalStateException.class.getName());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void cancellationAfterDispatchUsesFencedUnknownCompletion(boolean leaseCurrent) {
        DurableProcessRuntime program = loadProgram("dispatchCancelled", "");
        CapturingStore store =
                new CapturingStore(claim(program, DurableStore.EffectOperation.DISPATCH, 1, 0), leaseCurrent);
        DurableRuntimeMetrics metrics = new DurableRuntimeMetrics();

        assertThat(run(store, cache(program), metrics)).isTrue();
        assertThat(store.transition).isEqualTo(Transition.UNKNOWN);
        assertThat(store.delay).isZero();
        assertThat(store.reason).isEqualTo(ScriptException.class.getName());
        assertThat(metrics.count(Operation.EFFECT_DISPATCH, leaseCurrent ? Outcome.UNKNOWN : Outcome.LEASE_LOST)).isOne();
        assertThat(metrics.count(Operation.EFFECT_DISPATCH, Outcome.SUCCESS)).isZero();
    }

    @Test
    void returnedResultUsesOriginalEvidencePathAfterInvocationLosesLease() {
        DurableProcessRuntime program = loadComponentProgram();
        CapturingStore store = new CapturingStore(claim(program, DurableStore.EffectOperation.DISPATCH, 1, 0));
        DurableActionInvoker actions = new DurableActionInvoker(new ProcessComponentResolver() {
                    @Override
                    public <T> T resolve(String name, Class<T> requiredType) {
                        store.leaseCurrent = false;
                        return requiredType.cast(new WorkerActions());
                    }
                }, ScriptExecutorRegistry.from(List.of()), getClass().getClassLoader());
        assertThat(run(store, cache(program), new DurableRuntimeMetrics(), actions)).isTrue();
        assertThat(store.leaseCurrent).isFalse();
        assertThat(store.transition).isEqualTo(Transition.COMPLETED);
        assertThat(store.completionEnvelopes).hasSize(1);
    }

    @Test
    void componentResolverSideEffectFailureKeepsBegunAttemptUnknown() {
        DurableProcessRuntime program = loadComponentProgram();
        CapturingStore store = new CapturingStore(claim(program, DurableStore.EffectOperation.DISPATCH, 1, 0));
        AtomicInteger externalWrites = new AtomicInteger();
        List<DurableStore.EffectLease> beginsObservedByResolver = new ArrayList<>();
        List<EffectInvocation> authoritiesObservedByResolver = new ArrayList<>();
        DurableActionInvoker actions = new DurableActionInvoker(new ProcessComponentResolver() {
                    @Override
                    public <T> T resolve(String name, Class<T> requiredType) {
                        beginsObservedByResolver.addAll(store.invocationBegins);
                        EffectInvocation.current().ifPresent(authoritiesObservedByResolver::add);
                        externalWrites.incrementAndGet();
                        throw new IllegalStateException("lazy component initialization failed after external write");
                    }
                }, ScriptExecutorRegistry.from(List.of()), getClass().getClassLoader());

        assertThat(actions.isStructurallyReady(
                (ActionPlan) program.machinePlan().semanticPlan().requireNode("effect").operation()))
            .isTrue();
        assertThat(externalWrites).hasValue(0);
        assertThat(store.invocationBegins).isEmpty();
        assertThat(run(store, cache(program), new DurableRuntimeMetrics(), actions)).isTrue();

        assertThat(externalWrites).hasValue(1);
        assertThat(store.transition).isEqualTo(Transition.UNKNOWN);
        assertThat(store.readinessCode).isNull();
        assertThat(store.reason).isEqualTo(IllegalStateException.class.getName());
        assertThat(store.invocationBegins).containsExactly(store.claim.lease());
        assertThat(beginsObservedByResolver).containsExactly(store.claim.lease());
        assertThat(authoritiesObservedByResolver).hasSize(1);
        assertThat(authoritiesObservedByResolver.get(0).effectId()).isEqualTo(store.claim
            .lease()
            .effectId()
            .toString());
        assertThat(EffectInvocation.current()).isEmpty();
    }

    @Test
    void missingCapabilityBacksOffButInvalidPersistedInputRequiresReview() {
        DurableProcessRuntime program = loadProgram("dispatchSuccess", "");
        DurableStore.EffectClaim validClaim = claim(program, DurableStore.EffectOperation.DISPATCH, 1, 0);
        CapturingStore missingProgram = new CapturingStore(validClaim);

        assertThat(run(missingProgram, new InMemoryDurableProcessRuntimeCache())).isTrue();
        assertThat(missingProgram.transition).isEqualTo(Transition.RELEASED);
        assertThat(missingProgram.readinessCode).isEqualTo(EffectReadinessCode.PROCESS_RUNTIME_NOT_READY);
        assertThat(missingProgram.delay).isEqualTo(READINESS_BACKOFF);

        DurableStore.EffectClaim invalidInput = new DurableStore.EffectClaim(validClaim.lease(), validClaim.runId(),
                validClaim.rootProcess(), validClaim.processId(), validClaim.frontierId(), validClaim.elementId(),
                validClaim.operation(), validClaim.dispatchAttempts(), validClaim.reconcileAttempts(),
                new DurableStore.Envelope("not-json".getBytes(StandardCharsets.UTF_8)), validClaim.recoveryPlan(),
                validClaim.createdAt(), validClaim.unknownSince(), validClaim.authorityTime(), validClaim.leaseUntil());
        CapturingStore malformed = new CapturingStore(invalidInput);

        assertThat(run(malformed, cache(program))).isTrue();
        assertThat(malformed.transition).isEqualTo(Transition.REVIEW_REQUIRED);
        assertThat(malformed.reason).isEqualTo("EFFECT_INPUT_INVALID");
        assertThat(malformed.readinessCode).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"broken\"", "{}", "1.5", "2147483648"})
    void persistedScalarInputTypeMismatchRequiresReviewBeforeInvocation(String invalidValue) {
        String xml = """
            <bpm code="effect.worker">
              <var name="request" dataType="java.lang.Integer" inOutType="param"/>
              <start id="start" g="0,0,32,32"><transition to="effect"/></start>
              <autoTask id="effect" g="60,0,100,40">
                <action type="class" execution="effect" class="%s" method="scalarInput">
                  <input source="request" target="request" dataType="java.lang.Integer"/>
                </action>
                <transition to="end"/>
              </autoTask>
              <end id="end" g="200,0,32,32"/>
            </bpm>
            """
            .formatted(WorkerActions.class.getName());
        DurableProcessRuntime program = compileProgramXml(xml, "effect-worker-scalar");
        DurableStore.EffectClaim validClaim =
                claim(program, program.processId(), DurableStore.EffectOperation.DISPATCH, 1, 0, Map.of("request", 7));
        String valid = new String(validClaim.input().payload(), StandardCharsets.UTF_8);
        String corrupt = valid.replace("\"request\":7", "\"request\":" + invalidValue);
        assertThat(corrupt).isNotEqualTo(valid);
        DurableStore.EffectClaim changed = new DurableStore.EffectClaim(validClaim.lease(), validClaim.runId(),
                validClaim.rootProcess(), validClaim.processId(), validClaim.frontierId(), validClaim.elementId(),
                validClaim.operation(), validClaim.dispatchAttempts(), validClaim.reconcileAttempts(),
                new DurableStore.Envelope(corrupt.getBytes(StandardCharsets.UTF_8)), validClaim.recoveryPlan(),
                validClaim.createdAt(), validClaim.unknownSince(), validClaim.authorityTime(), validClaim.leaseUntil());
        CapturingStore store = new CapturingStore(changed);

        assertThat(run(store, cache(program))).isTrue();
        assertThat(store.transition).isEqualTo(Transition.REVIEW_REQUIRED);
        assertThat(store.reason).isEqualTo("EFFECT_INPUT_INVALID");
        assertThat(store.readinessCode).isNull();
        assertThat(store.invocationBegins).isEmpty();
        assertThat(WorkerActions.DISPATCH_CALLS).hasValue(0);
    }

    @Test
    void temporaryEffectInputRestorationFailureBacksOffWithoutLosingValidPayload() {
        String inputType = RestoredEffectInput.class.getName();
        String xml = """
            <bpm code="effect.worker">
              <var name="request" dataType="%s" inOutType="param"/>
              <start id="start" g="0,0,32,32"><transition to="effect"/></start>
              <autoTask id="effect" g="60,0,100,40">
                <action type="class" execution="effect" class="%s" method="restoredInput">
                  <input source="request" target="request" dataType="%s"/>
                </action>
                <transition to="end"/>
              </autoTask>
              <end id="end" g="200,0,32,32"/>
            </bpm>
            """
            .formatted(inputType, WorkerActions.class.getName(), inputType);
        DurableProcessRuntime program = compileProgramXml(xml, "effect-worker-restoration");
        DurableStore.EffectClaim claim = claim(program, program.processId(), DurableStore.EffectOperation.DISPATCH, 1, 0,
                Map.of("request", new RestoredEffectInput(7)));
        WorkerActions.DISPATCH_CALLS.set(0);
        WorkerActions.CAPTURED_OUTCOME = null;
        rejectEffectInputRestoration = true;
        try {
            CapturingStore unavailable = new CapturingStore(claim);
            assertThat(run(unavailable, cache(program))).isTrue();
            assertThat(unavailable.transition).isEqualTo(Transition.RELEASED);
            assertThat(unavailable.readinessCode).isEqualTo(EffectReadinessCode.ACTION_NOT_READY);
            assertThat(unavailable.delay).isEqualTo(READINESS_BACKOFF);
            assertThat(unavailable.invocationBegins).isEmpty();
            assertThat(WorkerActions.DISPATCH_CALLS).hasValue(0);
        } finally {
            rejectEffectInputRestoration = false;
        }

        CapturingStore restored = new CapturingStore(claim);
        assertThat(run(restored, cache(program))).isTrue();
        assertThat(restored.transition).isEqualTo(Transition.COMPLETED);
        assertThat(restored.invocationBegins).containsExactly(claim.lease());
        assertThat(WorkerActions.DISPATCH_CALLS).hasValue(1);
    }

    @Test
    void manualRecoveryRequiresOperatorReviewWithoutCallingApplicationCode() {
        DurableProcessRuntime program = loadProgram("dispatchFailure", "");
        CapturingStore store = new CapturingStore(claim(program, DurableStore.EffectOperation.RECONCILE, 1, 0));

        assertThat(run(store, new InMemoryDurableProcessRuntimeCache())).isTrue();
        assertThat(store.transition).isEqualTo(Transition.REVIEW_REQUIRED);
        assertThat(store.reason).isEqualTo("MANUAL_EFFECT_OUTCOME_UNKNOWN");
    }

    @Test
    void retryRecoveryRedispatchesOnlyWhileAttemptsRemain() {
        String policy = "<effectPolicy recovery=\"retry\" maxAttempts=\"3\" recoveryDelay=\"PT2S\"/>";
        DurableProcessRuntime program = loadProgram("dispatchFailure", policy);
        CapturingStore retry = new CapturingStore(claim(program, DurableStore.EffectOperation.RECONCILE, 2, 0));

        assertThat(run(retry, new InMemoryDurableProcessRuntimeCache())).isTrue();
        assertThat(retry.transition).isEqualTo(Transition.REDISPATCHED);
        assertThat(retry.delay).isEqualTo(Duration.ofSeconds(2));

        CapturingStore exhausted = new CapturingStore(claim(program, DurableStore.EffectOperation.RECONCILE, 3, 0));
        assertThat(run(exhausted, new InMemoryDurableProcessRuntimeCache())).isTrue();
        assertThat(exhausted.transition).isEqualTo(Transition.REVIEW_REQUIRED);
        assertThat(exhausted.reason).isEqualTo("EFFECT_DISPATCH_ATTEMPTS_EXHAUSTED");
    }

    @Test
    void committedRecoveryPlanOverridesCurrentProgramPolicy() {
        String currentPolicy = "<effectPolicy recovery=\"retry\" maxAttempts=\"3\" recoveryDelay=\"PT2S\"/>";
        DurableProcessRuntime program = loadProgram("dispatchFailure", currentPolicy);
        DurableStore.EffectClaim current = claim(program, DurableStore.EffectOperation.RECONCILE, 1, 1);
        DurableStore.EffectClaim frozenManual = new DurableStore.EffectClaim(current.lease(), current.runId(),
                current.rootProcess(), current.processId(), current.frontierId(), current.elementId(),
                current.operation(), current.dispatchAttempts(), current.reconcileAttempts(), current.input(),
                EffectRecoveryPlan.manual(), current.createdAt(), current.unknownSince(), current.authorityTime(),
                current.leaseUntil());
        CapturingStore store = new CapturingStore(frozenManual);

        assertThat(run(store, cache(program))).isTrue();
        assertThat(store.transition).isEqualTo(Transition.REVIEW_REQUIRED);
        assertThat(store.reason).isEqualTo("MANUAL_EFFECT_OUTCOME_UNKNOWN");
    }

    @ParameterizedTest
    @CsvSource({"true,42", "false,42", "true,invalid", "false,invalid"})
    void coldReconcileBindsThePersistedRequestBeforeBeginningInvocation(boolean interpreted, String savedValue) {
        String xml = reconcileInputDefinition("String", "int");
        DurableProcessRuntime program = compileProgramXml(xml, "effect-worker-request");
        byte[] bytes = xml.getBytes(StandardCharsets.UTF_8);
        String digest = ProcessDefinitionDigest.compute(ProcessModelType.TBBPM, PROCESS.code(), bytes);
        UUID id = DurableProcessIdentity.fromDefinitionDigest(digest);
        CapturingStore store = new CapturingStore(
                claim(program, id, DurableStore.EffectOperation.RECONCILE, 1, 1, Map.of("effectId", savedValue)));
        store.storedProcess = new DurableStore.StoredProcess(id, PROCESS.code(), ProcessModelType.TBBPM, bytes, digest,
                CREATED_AT);
        store.interpreted = interpreted;
        var cache = new InMemoryDurableProcessRuntimeCache();
        assertThat(run(store, cache)).isTrue();
        if ("42".equals(savedValue)) {
            assertThat(store.transition).isEqualTo(Transition.COMPLETED);
            assertThat(store.invocationBegins).containsExactly(store.claim.lease());
        } else {
            assertThat(store.transition).isEqualTo(Transition.REVIEW_REQUIRED);
            assertThat(store.reason).isEqualTo("EFFECT_RECONCILE_INPUT_INVALID");
            assertThat(store.invocationBegins).isEmpty();
        }
        assertThat(processes(store, cache)
            .loadRuntime(id)
            .valueSerializer()
            .decodeEffectInput("effect", store.claim.input().payload()))
            .containsEntry("effectId", savedValue);
    }

    @Test
    void newSubmissionRejectsAnIncompatibleReconcileDeclaration() {
        CapturingStore store =
                new CapturingStore(
                        claim(loadProgram("countedDispatch", ""), DurableStore.EffectOperation.DISPATCH, 1, 0));
        String xml = reconcileInputDefinition("Boolean", "java.util.UUID");
        assertThatThrownBy(() -> processes(store, new InMemoryDurableProcessRuntimeCache())
            .register(com.alibaba.compileflow.engine.ProcessDefinition.inline(ProcessModelType.TBBPM, PROCESS.code(),
                    xml)))
            .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getContext())
                .containsEntry("problemCode", "DURABLE_RECONCILE_INPUT_TYPE_INVALID")
                .containsEntry("nodeId", "effect"));
    }

    @Test
    void unavailableReconcileInputTypeWaitsForRuntimeReadiness() {
        String xml = reconcileInputDefinition("String", "unavailable.ApplicationType");
        byte[] bytes = xml.getBytes(StandardCharsets.UTF_8);
        String digest = ProcessDefinitionDigest.compute(ProcessModelType.TBBPM, PROCESS.code(), bytes);
        UUID id = DurableProcessIdentity.fromDefinitionDigest(digest);
        CapturingStore store = new CapturingStore(
                claim(loadProgram("countedDispatch", ""), id, DurableStore.EffectOperation.DISPATCH, 1, 0));
        store.storedProcess = new DurableStore.StoredProcess(id, PROCESS.code(), ProcessModelType.TBBPM, bytes, digest,
                CREATED_AT);
        assertThat(run(store, new InMemoryDurableProcessRuntimeCache())).isTrue();
        assertThat(store.readinessCode).isEqualTo(EffectReadinessCode.PROCESS_RUNTIME_NOT_READY);
        assertThat(store.transition).isEqualTo(Transition.RELEASED);
        assertThat(store.invocationBegins).isEmpty();
    }

    private String reconcileInputDefinition(String sourceType, String targetType) {
        return """
                <bpm code="effect.worker">
                  <var name="requested" dataType="%2$s" inOutType="param"/>
                  <start id="start"><transition to="effect"/></start>
                  <autoTask id="effect">
                    <action type="class" execution="effect" class="%1$s" method="dispatchSuccess">
                      <input source="requested" target="effectId" dataType="%2$s"/>
                      <effectPolicy recovery="reconcile" maxAttempts="1" maxReconcileAttempts="1" recoveryDelay="PT1S">
                        <reconcileAction type="class" class="%1$s" method="reconcileNumber">
                          <input source="effectId" target="number" dataType="%3$s"/>
                        </reconcileAction>
                      </effectPolicy>
                    </action><transition to="end"/>
                  </autoTask><end id="end"/>
                </bpm>
                """
            .formatted(WorkerActions.class.getName(), sourceType, targetType);
    }

    @Test
    void unavailableReconcileActionReleasesBeforeInvocation() {
        DurableProcessRuntime program = loadProgram("dispatchFailure", reconcilePolicy("reconcileUnknown"));
        CapturingStore store = new CapturingStore(claim(program, DurableStore.EffectOperation.RECONCILE, 1, 1));
        DurableProcessRuntime withoutReconcileAction = withoutReconcileCapability(program);

        assertThat(run(store, cache(withoutReconcileAction))).isTrue();
        assertThat(store.transition).isEqualTo(Transition.RELEASED);
        assertThat(store.delay).isEqualTo(READINESS_BACKOFF);
        assertThat(store.readinessCode).isEqualTo(EffectReadinessCode.RECONCILE_ACTION_NOT_READY);
    }

    @Test
    void reconcileRunsWhenDispatchImplementationIsUnavailable() {
        String xml = """
            <bpm code="effect.worker">
              <start id="start" g="0,0,32,32"><transition to="effect"/></start>
              <autoTask id="effect" g="60,0,100,40">
                <action type="class" execution="effect" class="missing.Dispatch" method="dispatch">
                  %s
                </action>
                <transition to="end"/>
              </autoTask>
              <end id="end" g="200,0,32,32"/>
            </bpm>
            """
            .formatted(reconcilePolicy("reconcileConfirmed"));
        DurableProcessRuntime program = compileProgramXml(xml, "effect-worker-reconcile-only");
        CapturingStore dispatch = new CapturingStore(claim(program, DurableStore.EffectOperation.DISPATCH, 1, 0));
        assertThat(run(dispatch, cache(program))).isTrue();
        assertThat(dispatch.transition).isEqualTo(Transition.RELEASED);
        assertThat(dispatch.readinessCode).isEqualTo(EffectReadinessCode.ACTION_NOT_READY);
        assertThat(dispatch.invocationBegins).isEmpty();

        CapturingStore reconcile = new CapturingStore(claim(program, DurableStore.EffectOperation.RECONCILE, 1, 1));
        assertThat(run(reconcile, cache(program))).isTrue();
        assertThat(reconcile.transition).isEqualTo(Transition.COMPLETED);
        assertThat(reconcile.readinessCode).isNull();
        assertThat(reconcile.invocationBegins).containsExactly(reconcile.claim.lease());
    }

    @Test
    void reconcileEvidenceMapsToCompletionRedispatchOrContinuedUnknown() {
        assertReconcile("reconcileConfirmed", 1, Transition.COMPLETED, null);
        assertReconcile("reconcileNotExecuted", 1, Transition.NOT_EXECUTED, null);
        assertReconcile("reconcileNotExecuted", 3, Transition.NOT_EXECUTED, null);
        assertReconcile("reconcileUnknown", 1, Transition.UNKNOWN, "RECONCILE_STILL_UNKNOWN");
        assertReconcile("reconcileInvalid", 1, Transition.UNKNOWN, "INVALID_RECONCILE_RESULT");
        assertReconcile("reconcileFailure", 1, Transition.UNKNOWN, IllegalArgumentException.class.getName());
    }

    @Test
    void recoveryDeadlineAndAttemptLimitFailClosedToReview() {
        DurableProcessRuntime program = loadProgram("dispatchFailure", reconcilePolicy("reconcileUnknown"));
        DurableStore.EffectClaim activeClaim = claim(program, DurableStore.EffectOperation.RECONCILE, 1, 1);
        DurableStore.EffectClaim expired = new DurableStore.EffectClaim(activeClaim.lease(), activeClaim.runId(),
                activeClaim.rootProcess(), activeClaim.processId(), activeClaim.frontierId(), activeClaim.elementId(),
                activeClaim.operation(), activeClaim.dispatchAttempts(), activeClaim.reconcileAttempts(),
                activeClaim.input(), activeClaim.recoveryPlan(), activeClaim.createdAt(), activeClaim.unknownSince(),
                activeClaim.createdAt().plus(Duration.ofHours(1)), activeClaim.leaseUntil());
        CapturingStore deadline = new CapturingStore(expired);

        assertThat(run(deadline, cache(program))).isTrue();
        assertThat(deadline.transition).isEqualTo(Transition.REVIEW_REQUIRED);
        assertThat(deadline.reason).isEqualTo("EFFECT_DEADLINE_EXCEEDED");

        CapturingStore attempts = new CapturingStore(claim(program, DurableStore.EffectOperation.RECONCILE, 1, 3));
        assertThat(run(attempts, cache(program))).isTrue();
        assertThat(attempts.transition).isEqualTo(Transition.REVIEW_REQUIRED);
        assertThat(attempts.reason).isEqualTo("EFFECT_RECONCILE_ATTEMPTS_EXHAUSTED");
    }

    @Test
    void expiredRetryDispatchRequiresReviewBeforeApplicationLoading() {
        DurableProcessRuntime program = loadProgram("countedDispatch",
                "<effectPolicy recovery=\"retry\" maxAttempts=\"3\" recoveryDelay=\"PT2S\" maxRecoveryDuration=\"PT30M\"/>");
        var original = claim(program, DurableStore.EffectOperation.DISPATCH, 2, 0);
        var expired = new DurableStore.EffectClaim(original.lease(), original.runId(), original.rootProcess(),
                original.processId(), original.frontierId(), original.elementId(), original.operation(),
                original.dispatchAttempts(), original.reconcileAttempts(), original.input(), original.recoveryPlan(),
                CREATED_AT, CREATED_AT, CREATED_AT.plus(Duration.ofHours(1)), original.leaseUntil());
        CapturingStore store = new CapturingStore(expired);
        assertThat(run(store, new InMemoryDurableProcessRuntimeCache())).isTrue();
        assertThat(store.transition).isEqualTo(Transition.REVIEW_REQUIRED);
        assertThat(store.reason).isEqualTo("EFFECT_DEADLINE_EXCEEDED");
        assertThat(WorkerActions.DISPATCH_CALLS).hasValue(0);
    }

    @Test
    void rejectedResultEvidenceIsObservedSeparatelyFromLeaseLoss() {
        DurableProcessRuntime program = loadProgram("dispatchSuccess", "");
        CapturingStore store = new CapturingStore(claim(program, DurableStore.EffectOperation.DISPATCH, 1, 0), false);
        DurableRuntimeMetrics metrics = new DurableRuntimeMetrics();

        assertThat(run(store, cache(program), metrics)).isTrue();

        assertThat(metrics.count(Operation.EFFECT_DISPATCH, Outcome.CLAIMED)).isOne();
        assertThat(metrics.count(Operation.EFFECT_DISPATCH, Outcome.RESULT_REJECTED)).isOne();
        assertThat(metrics.count(Operation.EFFECT_DISPATCH, Outcome.LEASE_LOST)).isZero();
        assertThat(metrics.count(Operation.EFFECT_DISPATCH, Outcome.SUCCESS)).isZero();
    }

    private void assertReconcile(String method, int dispatchAttempts, Transition expectedTransition,
            String expectedReason) {
        DurableProcessRuntime program = loadProgram("dispatchFailure", reconcilePolicy(method));
        CapturingStore store =
                new CapturingStore(claim(program, DurableStore.EffectOperation.RECONCILE, dispatchAttempts, 1));

        assertThat(run(store, cache(program))).isTrue();
        assertThat(store.transition).isEqualTo(expectedTransition);
        if (expectedReason != null) {
            assertThat(store.reason).isEqualTo(expectedReason);
        }
    }

    private boolean run(CapturingStore store, InMemoryDurableProcessRuntimeCache cache) {
        return run(store, cache, new DurableRuntimeMetrics());
    }

    private boolean run(CapturingStore store, InMemoryDurableProcessRuntimeCache cache, DurableRuntimeMetrics metrics) {
        DurableActionInvoker actions = new DurableActionInvoker(ProcessComponentResolver.disabled(),
                ScriptExecutorRegistry.from(List.of()), getClass().getClassLoader());
        return run(store, cache, metrics, actions);
    }

    private boolean run(CapturingStore store, InMemoryDurableProcessRuntimeCache cache, DurableRuntimeMetrics metrics,
            DurableActionInvoker actions) {
        try (DurableLeaseRenewer renewer = new DurableLeaseRenewer(store.proxy(), LEASE_DURATION)) {
            return new DurableEffectWorker(store.proxy(), processes(store, cache), actions,
                    new DurableEffectWorkerOptions("effect-worker", READINESS_BACKOFF), renewer, metrics)
                .runOnce(store.claim == null ? DurableStore.EffectOperation.DISPATCH : store.claim.operation());
        }
    }

    private DurableProcessRuntimeManager processes(CapturingStore store, InMemoryDurableProcessRuntimeCache cache) {
        return new DurableProcessRuntimeManager(store.proxy(), cache,
                store.interpreted
                ? new DurableInterpretedProgramCompiler()
                : new DurableJavaProgramCompiler(JavaDiagnosticsConfig.defaults()), ProcessDefinitionConfig.defaults(),
                getClass().getClassLoader(), 32, DurableVersionDefinitionSource.empty());
    }

    private InMemoryDurableProcessRuntimeCache cache(DurableProcessRuntime program) {
        InMemoryDurableProcessRuntimeCache cache = new InMemoryDurableProcessRuntimeCache();
        cache.cacheExact(program);
        return cache;
    }

    private DurableProcessRuntime withoutReconcileCapability(DurableProcessRuntime program) {
        DurableMachinePlan original = program.machinePlan();
        ProcessSemanticPlan semantics = original.semanticPlan();
        ProcessSemanticPlan.NodePlan effectNode = semantics.requireNode("effect");
        ActionPlan effect = (ActionPlan) effectNode.operation();
        EffectPolicyPlan policy = effect.effectPolicy();
        ReconcilePlan reconcile = policy.reconcileAction();
        ReconcilePlan unavailableReconcile =
                new ReconcilePlan(new ActionInvocation.Script("unavailable-reconcile", "result"), reconcile.inputs());
        ActionPlan unavailableEffect = new ActionPlan(effect.execution(), effect.invocation(), effect.inputs(),
                effect.output(), effect.invocationPolicy(),
                new EffectPolicyPlan(policy.recoveryPlanVariable(), policy.recovery(), policy.maxAttempts(),
                        policy.maxReconcileAttempts(), policy.recoveryDelay(), policy.maxRecoveryDuration(),
                        unavailableReconcile));
        Map<String, ProcessSemanticPlan.NodePlan> nodes = new LinkedHashMap<>(semantics.getNodes());
        nodes.put(effectNode.id(),
                new ProcessSemanticPlan.NodePlan(effectNode.id(), effectNode.kind(), effectNode.scopeId(),
                        effectNode.scopeBoundary(), effectNode.outgoingTransitions(), effectNode.controlCondition(),
                        unavailableEffect, effectNode.iteration()));
        ProcessSemanticPlan unavailableSemantics =
                new ProcessSemanticPlan(semantics.getProcessCode(), semantics.getVariables(), nodes);
        DurableMachinePlan unavailableMachine = new DurableMachinePlan(unavailableSemantics, original.entryNodeId(),
                original.stateSchema(), original.steps(), original.iterations());
        return new DurableProcessRuntime(program.processId(), program.processCode(), program.modelType(),
                program.definitionDigest(), unavailableMachine, program.program(),
                new DurableValueSerializer(unavailableMachine), program.scriptPrograms(),
                DurableValueMappings.compile(unavailableMachine, Thread.currentThread().getContextClassLoader(),
                        JavaDiagnosticsConfig.defaults()));
    }

    private DurableProcessRuntime loadProgram(String dispatchMethod, String policy) {
        String effectIdInput = policy.isBlank()
                ? ""
                : """
                    <input target="effectId" dataType="java.lang.String"
                         metadata="effectId"/>
                    """;
        String xml = """
            <bpm code="effect.worker">
              <start id="start" g="0,0,32,32"><transition to="effect"/></start>
              <autoTask id="effect" g="60,0,100,40">
                <action type="class" execution="effect" class="%s" method="%s">
                    %s

                  %s
                </action>
                <transition to="end"/>
              </autoTask>
              <end id="end" g="200,0,32,32"/>
            </bpm>
            """
            .formatted(WorkerActions.class.getName(), dispatchMethod, effectIdInput, policy);
        return compileProgramXml(xml, "effect-worker");
    }

    private DurableProcessRuntime loadComponentProgram() {
        String xml = """
            <bpm code="effect.worker">
              <start id="start" g="0,0,32,32"><transition to="effect"/></start>
              <autoTask id="effect" g="60,0,100,40">
                <action type="bean" execution="effect" bean="effectBean" class="%s" method="dispatchSuccess"/>
                <transition to="end"/>
              </autoTask>
              <end id="end" g="200,0,32,32"/>
            </bpm>
            """
            .formatted(WorkerActions.class.getName());
        return compileProgramXml(xml, "effect-worker-component");
    }

    private DurableProcessRuntime compileProgramXml(String xml, String sourceName) {
        byte[] definitionBytes = xml.getBytes(StandardCharsets.UTF_8);
        var model = TbbpmXmlParser.getInstance().parse(FlowSource.of(sourceName, definitionBytes));
        DurableMachinePlan machinePlan = DurableCompilerTestSupport.lower(model);
        var program = new DurableJavaProgramCompiler(JavaDiagnosticsConfig.defaults())
            .compile(machinePlan, getClass().getClassLoader());
        String digest = ProcessDefinitionDigest.compute(ProcessModelType.TBBPM, PROCESS.code(), definitionBytes);
        return new DurableProcessRuntime(DurableProcessIdentity.fromDefinitionDigest(digest), PROCESS.code(),
                ProcessModelType.TBBPM, digest, machinePlan, program, new DurableValueSerializer(machinePlan), Map.of(),
                DurableValueMappings.compile(machinePlan, Thread.currentThread().getContextClassLoader(),
                        JavaDiagnosticsConfig.defaults()));
    }

    private String reconcilePolicy(String method) {
        return """
            <effectPolicy recovery="reconcile" maxAttempts="3" maxReconcileAttempts="2"
                          recoveryDelay="PT2S" maxRecoveryDuration="PT30M">
              <reconcileAction type="class" class="%s" method="%s"/>
            </effectPolicy>
            """
            .formatted(WorkerActions.class.getName(), method);
    }

    private DurableStore.EffectClaim claim(DurableProcessRuntime program, DurableStore.EffectOperation operation,
            int dispatchAttempts, int reconcileAttempts) {
        return claim(program, program.processId(), operation, dispatchAttempts, reconcileAttempts);
    }

    private DurableStore.EffectClaim claim(DurableProcessRuntime program, UUID processId,
            DurableStore.EffectOperation operation, int dispatchAttempts, int reconcileAttempts) {
        return claim(program, processId, operation, dispatchAttempts, reconcileAttempts, Map.of());
    }

    private DurableStore.EffectClaim claim(DurableProcessRuntime program, UUID processId,
            DurableStore.EffectOperation operation, int dispatchAttempts, int reconcileAttempts,
            Map<String, Object> input) {
        DurableStore.EffectLease lease = new DurableStore.EffectLease(RUN_ID, UUID.randomUUID(), UUID.randomUUID());
        EffectPolicyPlan policy = effectPolicy(program);
        DurableStore.RunProcess process =
                new DurableStore.RunProcess(processId, PROCESS.namespace(), PROCESS.code(), PROCESS);
        return new DurableStore.EffectClaim(lease, RUN_ID, process, processId, "root", "effect", operation,
                dispatchAttempts, reconcileAttempts,
                new DurableStore.Envelope(program.valueSerializer().encodeEffectInput("effect", input)),
                recoveryPlan(policy), CREATED_AT,
                operation == DurableStore.EffectOperation.RECONCILE ? CREATED_AT : null, CREATED_AT.plusSeconds(60),
                CREATED_AT.plus(LEASE_DURATION));
    }

    private static EffectPolicyPlan effectPolicy(DurableProcessRuntime program) {
        return ((ActionPlan) program.machinePlan().semanticPlan().requireNode("effect").operation()).effectPolicy();
    }

    private static EffectRecoveryPlan recoveryPlan(EffectPolicyPlan policy) {
        return switch (policy.recovery()) {
            case MANUAL -> EffectRecoveryPlan.manual();
            case RETRY -> EffectRecoveryPlan.retry(policy.maxAttempts(), policy.recoveryDelay(),
                    policy.maxRecoveryDuration());
            case RECONCILE -> EffectRecoveryPlan.reconcile(policy.maxAttempts(), policy.maxReconcileAttempts(),
                    policy.recoveryDelay(), policy.maxRecoveryDuration());
        };
    }

    enum Transition {
        COMPLETED,
        UNKNOWN,
        RELEASED,
        REDISPATCHED,
        NOT_EXECUTED,
        REVIEW_REQUIRED
    }

    private static final class CapturingStore {
        private final DurableStore.EffectClaim claim;
        private final List<DurableStore.EffectOperation> claimOperations = new ArrayList<>();
        private final List<DurableStore.EffectLease> invocationBegins = new ArrayList<>();
        private final DurableStore proxy;
        private final boolean transitionApplied;
        private boolean claimed;
        private boolean leaseCurrent = true;
        private boolean invocationAllowed = true;
        private DurableStore.StoredProcess storedProcess;
        private boolean interpreted;
        private Transition transition;
        private Duration delay;
        private EffectReadinessCode readinessCode;
        private String reason;
        private EffectFailureDiagnostic diagnostic;
        private DurableStore.Envelope result;
        private int completionFailures;
        private DurableStore.EffectResultReceipt resultReceipt = DurableStore.EffectResultReceipt.ACCEPTED;
        private boolean confirmationFailure;
        private final List<DurableStore.Envelope> completionEnvelopes = new ArrayList<>();

        private CapturingStore(DurableStore.EffectClaim claim) {
            this(claim, true);
        }

        private CapturingStore(DurableStore.EffectClaim claim, boolean transitionApplied) {
            this.claim = claim;
            this.transitionApplied = transitionApplied;
            InvocationHandler handler =
                    (instance, method, arguments) -> switch (method.getName()) {
                case "claimEffect" -> claim((DurableStore.EffectClaimRequest) arguments[0]);
                case "renewEffectLeases" -> leaseCurrent ? arguments[0] : Set.of();
                case "findProcess" -> Optional.ofNullable(storedProcess);
                case "beginEffectInvocation" -> {
                    if (!leaseCurrent || !invocationAllowed) {
                        yield false;
                    }
                    invocationBegins.add((DurableStore.EffectLease) arguments[0]);
                    yield true;
                }
                case "recordEffectResult" -> complete((DurableStore.Envelope) arguments[1]);
                case "markEffectUnknown" -> {
                    diagnostic = arguments.length == 4 ? (EffectFailureDiagnostic) arguments[3] : null;
                    yield transition(Transition.UNKNOWN, arguments[1], arguments[2], null);
                }
                case "releaseEffectBeforeInvocation" -> release((Duration) arguments[1],
                        (EffectReadinessCode) arguments[2]);
                case "confirmEffectNotExecuted" -> confirmNotExecuted((Duration) arguments[1]);
                case "scheduleEffectRedispatch" -> transition(Transition.REDISPATCHED, arguments[1], null, null);
                case "requestEffectReview" -> transition(Transition.REVIEW_REQUIRED, null, arguments[1], null);
                case "toString" -> "CapturingEffectStore";
                default -> throw new AssertionError("Unexpected Store call: " + method.getName());
            };
            proxy = (DurableStore) Proxy.newProxyInstance(DurableStore.class.getClassLoader(),
                    new Class<?>[] {DurableStore.class}, handler);
        }

        private DurableStore proxy() {
            return proxy;
        }

        private Optional<DurableStore.EffectClaim> claim(DurableStore.EffectClaimRequest request) {
            claimOperations.add(request.operation());
            if (!claimed && claim != null && claim.operation() == request.operation()) {
                claimed = true;
                return Optional.of(claim);
            }
            return Optional.empty();
        }

        private boolean confirmNotExecuted(Duration delay) {
            if (confirmationFailure) {
                throw new IllegalStateException("injected non-execution commit failure");
            }
            return transition(Transition.NOT_EXECUTED, delay, null, null);
        }

        private DurableStore.EffectResultReceipt complete(DurableStore.Envelope envelope) {
            completionEnvelopes.add(envelope);
            if (completionFailures-- > 0) {
                throw new IllegalStateException("injected completion transaction failure");
            }
            if (resultReceipt != DurableStore.EffectResultReceipt.ACCEPTED) {
                return resultReceipt;
            }
            return transition(Transition.COMPLETED, null, null, envelope)
                    ? DurableStore.EffectResultReceipt.ACCEPTED
                    : DurableStore.EffectResultReceipt.REJECTED;
        }

        private boolean transition(Transition value, Object delay, Object reason, Object result) {
            if (transition != null) {
                throw new AssertionError("Effect claim completed more than once");
            }
            transition = value;
            this.delay = (Duration) delay;
            this.reason = (String) reason;
            this.result = (DurableStore.Envelope) result;
            return transitionApplied;
        }

        private boolean release(Duration delay, EffectReadinessCode readinessCode) {
            this.readinessCode = readinessCode;
            return transition(Transition.RELEASED, delay, null, null);
        }
    }

    private static boolean rejectEffectInputRestoration;

    public record RestoredEffectInput(int value) {
        public RestoredEffectInput {
            if (rejectEffectInputRestoration) {
                throw new IllegalArgumentException("temporary Effect input restoration failure");
            }
        }
    }

    public static final class WorkerActions {
        private static final AtomicInteger DISPATCH_CALLS = new AtomicInteger();
        private static EffectInvocation INVOCATION;
        private static WaitOutcome CAPTURED_OUTCOME;
        private static List<String> MESSAGE;

        public void send(String to, String body) {
            MESSAGE = List.of(to, body);
        }

        public EffectReconcileOutcome<Void> confirm(String recipient, String content) {
            MESSAGE = List.of(recipient, content);
            return EffectReconcileOutcome.confirmed(null);
        }

        public void scalarInput(Integer request) {
            DISPATCH_CALLS.incrementAndGet();
        }

        public void restoredInput(RestoredEffectInput request) {
            DISPATCH_CALLS.incrementAndGet();
        }

        public void captureWaitInvocation(WaitOutcome waitOutcome) {
            CAPTURED_OUTCOME = waitOutcome;
            INVOCATION = EffectInvocation.current().orElseThrow();
        }

        public void captureInvocation() {
            INVOCATION = EffectInvocation.current().orElseThrow();
        }

        public void captureAndFail() {
            captureInvocation();
            throw new IllegalStateException("unknown outcome");
        }

        public char letter() {
            return 'A';
        }

        public String digits() {
            return "7";
        }

        public Integer nullInteger() {
            DISPATCH_CALLS.incrementAndGet();
            return null;
        }

        public String badDigits() {
            DISPATCH_CALLS.incrementAndGet();
            return "not-an-integer";
        }

        public EffectReconcileOutcome<String> reconcileBadDigits() {
            return EffectReconcileOutcome.confirmed("not-an-integer");
        }

        public List<Integer> unencodableIntegers() {
            DISPATCH_CALLS.incrementAndGet();
            return new java.util.AbstractList<Integer>() {
                @Override
                public Integer get(int index) {
                    throw new AssertionError("returned collection cannot be read");
                }

                @Override
                public int size() {
                    return 1;
                }
            };
        }

        public EffectReconcileOutcome<List<Integer>> reconcileUnencodableIntegers() {
            return EffectReconcileOutcome.confirmed(unencodableIntegers());
        }

        public List<Integer> integers() {
            DISPATCH_CALLS.incrementAndGet();
            return List.of(65);
        }

        public EffectReconcileOutcome<Character> reconcileLetter() {
            return EffectReconcileOutcome.confirmed('A');
        }

        public String countedResult() {
            DISPATCH_CALLS.incrementAndGet();
            return "known-result";
        }

        public EffectReconcileOutcome<String> countedReconcileResult() {
            return EffectReconcileOutcome.confirmed(countedResult());
        }

        public void countedDispatch() {
            DISPATCH_CALLS.incrementAndGet();
        }

        public void dispatchSuccess() {}

        public void dispatchSuccess(String effectId) {}

        public void dispatchDiagnosticFailure(String effectId) {
            throw diagnosticFailure();
        }

        public EffectReconcileOutcome<Void> reconcileDiagnosticFailure() {
            throw diagnosticFailure();
        }

        private static IllegalStateException diagnosticFailure() {
            DISPATCH_CALLS.incrementAndGet();
            var cause = new SQLException("private-sql", "secret-state");
            cause.setStackTrace(
                    new StackTraceElement[] {new StackTraceElement("example.Admission", "admit", "secret-file", 42)});
            return new IllegalStateException("private-payload", cause);
        }

        public void dispatchFailure() {
            throw new IllegalStateException("unknown outcome");
        }

        public void dispatchInterrupted(String effectId) throws InterruptedException {
            throw new InterruptedException("dispatch interrupted");
        }

        public EffectReconcileOutcome<Void> reconcileInterrupted() throws InterruptedException {
            throw new InterruptedException("reconcile interrupted");
        }

        public void dispatchHistoricalInterruption() {
            throw new IllegalStateException("business failure", new InterruptedException("historical cause"));
        }

        public void dispatchCancelled() {
            throw new ScriptException(ScriptException.Kind.CANCELLED, "response handling cancelled after dispatch");
        }

        public void dispatchFailure(String effectId) {
            throw new IllegalStateException("unknown outcome");
        }

        public EffectReconcileOutcome<Void> reconcileNumber(int number) {
            if (number != 42) {
                throw new AssertionError("Unexpected reconciled request value");
            }
            return EffectReconcileOutcome.confirmed(null);
        }

        public EffectReconcileOutcome<Void> reconcileConfirmed() {
            return EffectReconcileOutcome.confirmed(null);
        }

        public EffectReconcileOutcome<Void> reconcileNotExecuted() {
            return EffectReconcileOutcome.notExecuted();
        }

        public EffectReconcileOutcome<Void> reconcileUnknown() {
            return EffectReconcileOutcome.unknown();
        }

        public Object reconcileInvalid() {
            return "invalid";
        }

        public EffectReconcileOutcome<Void> reconcileFailure() {
            throw new IllegalArgumentException("still unknown");
        }
    }
}
