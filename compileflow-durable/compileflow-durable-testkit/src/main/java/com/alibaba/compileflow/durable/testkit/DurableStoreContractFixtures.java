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
package com.alibaba.compileflow.durable.testkit;

import com.alibaba.compileflow.durable.api.effect.EffectRecoveryPlan;
import com.alibaba.compileflow.durable.api.work.ActiveWait;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.ProcessDefinitionDigest;
import com.alibaba.compileflow.engine.ProcessModelType;
import java.util.Set;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class DurableStoreContractFixtures {
    static final UUID PROCESS_ID = UUID.fromString("00000000-0000-8000-8000-000000000001");
    static final long ROOT_INVOCATION_ID = 0;

    private DurableStoreContractFixtures() {
    }

    static ExecutorService concurrentExecutor() {
        return Executors.newFixedThreadPool(2, runnable -> {
            Thread thread = new Thread(runnable, "durable-store-contract-race");
            thread.setDaemon(true);
            return thread;
        });
    }

    static DurableStore.TurnCommit waitTurn(UUID waitId, long occurrenceSequence, String elementId, String event,
            String tokenDigest, DurableStore.Envelope continuation, DurableStore.Envelope outboxPayload) {
        return new DurableStore.TurnCommit(List.of(),
                List.of(
                        new DurableStore.WaitCommit(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.WAIT,
                                        waitId), occurrenceSequence, PROCESS_ID, ROOT_INVOCATION_ID, "root", elementId,
                                event, tokenDigest, null, outboxPayload)), new DurableStore.WaitingTurn(continuation));
    }

    static DurableStore.TurnCommit waitDeadlineTurn(UUID waitId, long occurrenceSequence, String elementId, String event,
            String tokenDigest, Duration deadlineAfter, DurableStore.Envelope continuation,
            DurableStore.Envelope outboxPayload) {
        return new DurableStore.TurnCommit(List.of(),
                List.of(
                        new DurableStore.WaitCommit(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.WAIT,
                                        waitId), occurrenceSequence, PROCESS_ID, ROOT_INVOCATION_ID, "root", elementId,
                                event, tokenDigest, deadlineAfter, outboxPayload)),
                new DurableStore.WaitingTurn(continuation));
    }

    static DurableStore.TurnCommit timerTurn(UUID waitId, long occurrenceSequence, String elementId, Duration delay,
            Instant dueAt, DurableStore.Envelope continuation) {
        return new DurableStore.TurnCommit(List.of(),
                List.of(
                        new DurableStore.TimerCommit(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.TIMER,
                                        waitId), occurrenceSequence, PROCESS_ID, ROOT_INVOCATION_ID, "root", elementId,
                                delay, dueAt)), new DurableStore.WaitingTurn(continuation));
    }

    static DurableStore.TurnCommit effectTurn(UUID effectId, long occurrenceSequence, String elementId,
            DurableStore.Envelope input, DurableStore.Envelope continuation) {
        return effectTurn(effectId, occurrenceSequence, elementId, input, continuation, EffectRecoveryPlan.manual());
    }

    static DurableStore.TurnCommit effectTurn(UUID effectId, long occurrenceSequence, String elementId,
            DurableStore.Envelope input, DurableStore.Envelope continuation, EffectRecoveryPlan recoveryPlan) {
        return new DurableStore.TurnCommit(List.of(),
                List.of(
                        new DurableStore.EffectCommit(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.EFFECT,
                                        effectId), occurrenceSequence, PROCESS_ID, ROOT_INVOCATION_ID, "root", elementId,
                                recoveryPlan, input)), new DurableStore.WaitingTurn(continuation));
    }

    static DurableStore.TurnCommit runnableTurn(DurableStore.Envelope continuation) {
        return new DurableStore.TurnCommit(List.of(), List.of(), new DurableStore.RunnableTurn(continuation));
    }

    static DurableStore.TurnCommit succeededTurn(DurableStore.Envelope result) {
        return new DurableStore.TurnCommit(List.of(), List.of(), new DurableStore.SucceededTurn(result));
    }

    static DurableStore.TurnCommit failedTurn(String code, String message) {
        return new DurableStore.TurnCommit(List.of(), List.of(), new DurableStore.FailedTurn(code, message));
    }

    static DurableStore.TurnCommit consumeClaimedResults(DurableStore.RunClaim claim, DurableStore.TurnCommit commit) {
        return new DurableStore.TurnCommit(claim
                    .occurrenceResults()
                    .stream()
                    .map(DurableStore.OccurrenceResult::occurrence)
                    .toList(), commit.issuedOccurrences(), commit.state());
    }

    static DurableStore.Envelope envelope(String value) {
        return new DurableStore.Envelope(bytes(value));
    }

    static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    static DurableStore.StoredProcess registerProcess(DurableStore store, ProcessRef.Version process,
            ProcessRef.Version rootVersion, byte[] rootDefinition) {
        byte[] definition = process.equals(rootVersion)
                ? rootDefinition
                : bytes("process-definition:" + process.namespace() + ':' + process.code() + ':' + process.version());
        UUID processId = process.equals(rootVersion)
                ? PROCESS_ID
                : UUID.nameUUIDFromBytes(bytes(process.namespace() + ':' + process.code() + ':' + process.version()));
        String digest = ProcessDefinitionDigest.compute(ProcessModelType.BPMN, process.code(), definition);
        return store.registerProcess(
                new DurableStore.ProcessRegistration(processId, process.code(), ProcessModelType.BPMN, definition,
                        digest));
    }

    static DurableStore.TurnCommit twoEffectsTurn() {
        List<DurableStore.OccurrenceCommit> effects = List.of(new DurableStore.EffectCommit(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.EFFECT,
                                UUID.randomUUID()), 1, PROCESS_ID, ROOT_INVOCATION_ID, "effect-a", "effect-a",
                        EffectRecoveryPlan.manual(), envelope("input-a")),
                new DurableStore.EffectCommit(new DurableStore.OccurrenceKey(DurableStore.OccurrenceKind.EFFECT,
                                UUID.randomUUID()), 2, PROCESS_ID, ROOT_INVOCATION_ID, "effect-b", "effect-b",
                        EffectRecoveryPlan.manual(), envelope("input-b")));
        return new DurableStore.TurnCommit(List.of(), effects, new DurableStore.WaitingTurn(envelope("effects-waiting")));
    }

    static DurableStore.RunProcess runProcess(ProcessRef.Version version, DurableStore.StoredProcess stored) {
        return new DurableStore.RunProcess(stored.processId(), version.namespace(), stored.processCode(), version);
    }

    static DurableStore.NewRun newRun(ProcessRunId runId, DurableStore.RunProcess process,
            DurableStore.Envelope continuation) {
        return newRun(runId, process, continuation, null);
    }

    static DurableStore.NewRun newRun(ProcessRunId runId, DurableStore.RunProcess process,
            DurableStore.Envelope continuation, DurableStore.Envelope admissionFact) {
        return new DurableStore.NewRun(runId, process, Set.of(process.processId()), continuation, admissionFact);
    }

    static ActiveWait activeWait(DurableStore store, ProcessRunId runId) {
        return store
            .listActiveWork(new DurableStore.ActiveWorkQuery(runId, 0, 200))
            .items()
            .stream()
            .filter(ActiveWait.class::isInstance)
            .map(ActiveWait.class::cast)
            .findFirst()
            .orElseThrow();
    }
}
