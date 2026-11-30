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

import com.alibaba.compileflow.durable.runtime.process.DurableProcessRuntime;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.durable.api.run.RunRetryCode;
import com.alibaba.compileflow.engine.ProcessModelType;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Captures the worker's Store interaction without starting a database.
 */
final class CapturingTurnStore {
    int confirmations;
    int rejectConfirmation = Integer.MAX_VALUE;
    final Optional<DurableStore.RunClaim> claim;
    final boolean mutationApplied;
    boolean claimed;
    DurableStore.RunClaimRequest claimRequest;
    String mutation;
    DurableStore.RunLease committedLease;
    DurableStore.TurnCommit acceptedTurn;
    Object value;
    Duration delay;
    RunRetryCode reason;
    RuntimeException commitFailure;
    RuntimeException findFailure;
    final Map<Object, DurableStore.StoredProcess> processes = new LinkedHashMap<>();
    private final Instant now;

    CapturingTurnStore(Optional<DurableStore.RunClaim> claim, boolean mutationApplied, Instant now) {
        this.now = now;
        this.claim = claim;
        this.mutationApplied = mutationApplied;
    }

    void addProcess(DurableProcessRuntime process, String definition) {
        DurableStore.StoredProcess stored = new DurableStore.StoredProcess(process.processId(), process.processCode(),
                ProcessModelType.TBBPM, definition.getBytes(StandardCharsets.UTF_8), process.definitionDigest(), now);
        processes.put(process.processId(), stored);
    }

    DurableStore proxy() {
        InvocationHandler handler =
                (instance, method, arguments) -> switch (method.getName()) {
            case "registerProcess" -> register((DurableStore.ProcessRegistration) arguments[0]);
            case "findProcess" -> {
                if (findFailure != null) {
                    throw findFailure;
                }
                yield Optional.ofNullable(processes.get(arguments[0]));
            }
            case "claimRun" -> claim((DurableStore.RunClaimRequest) arguments[0]);
            case "renewRunLeases" -> ++confirmations >= rejectConfirmation ? Set.of() : arguments[0];
            case "commitTurn" -> {
                committedLease = (DurableStore.RunLease) arguments[0];
                if (commitFailure != null) {
                    throw commitFailure;
                }
                boolean applied = mutate(method.getName(), arguments[1], null, null);
                if (applied) {
                    acceptedTurn = (DurableStore.TurnCommit) arguments[1];
                }
                yield applied;
            }
            case "commitRunTermination" -> mutate(method.getName(), null, null, null);
            case "releaseRunAfterCapabilityLoss" -> mutate(method.getName(), null, arguments[1], null);
            case "releaseRunAfterFault" -> mutate(method.getName(), null, arguments[1], arguments[2]);
            case "toString" -> "CapturingTurnStore";
            default -> throw new AssertionError("Unexpected Store call: " + method.getName());
        };
        return (DurableStore) Proxy.newProxyInstance(DurableStore.class.getClassLoader(),
                new Class<?>[] {DurableStore.class}, handler);
    }

    DurableStore.StoredProcess register(DurableStore.ProcessRegistration registration) {
        DurableStore.StoredProcess existing = processes.get(registration.processId());
        if (existing != null) {
            return existing;
        }
        DurableStore.StoredProcess stored = new DurableStore.StoredProcess(registration.processId(),
                registration.processCode(), registration.modelType(), registration.definitionBytes(),
                registration.definitionDigest(), now);
        processes.put(registration.processId(), stored);
        return stored;
    }

    Optional<DurableStore.RunClaim> claim(DurableStore.RunClaimRequest request) {
        claimRequest = request;
        if (claimed) {
            return Optional.empty();
        }
        claimed = true;
        return claim;
    }

    boolean mutate(String operation, Object value, Object delay, Object reason) {
        if (mutation != null) {
            throw new AssertionError("Run claim completed more than once");
        }
        mutation = operation;
        this.value = value;
        this.delay = (Duration) delay;
        this.reason = (RunRetryCode) reason;
        return mutationApplied;
    }
}
