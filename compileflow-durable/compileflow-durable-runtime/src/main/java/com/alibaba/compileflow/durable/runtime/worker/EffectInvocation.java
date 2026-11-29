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

import com.alibaba.compileflow.common.codec.Sha256;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.Optional;

/**
 * Read-only first-party facts captured after the real lease and invocation checks succeed.
 *
 * <p>This documented integration bridge must match the first-party runtime version. Only
 * {@link #current()} and its immutable observation accessors are integration contracts; scope
 * publication and removal remain worker internals. It is not a general provider SPI.</p>
 *
 * <p>The worker manages its thread-local scope for a successfully admitted native Effect attempt.
 * The scope covers adapter invocation and synchronous failure settlement until worker cleanup
 * closes it. Asynchronous adapters may retain the observation but cannot reenter its scope.
 * The observation, including its token fingerprint and captured times, does not prove current
 * lease authority, is not a target authorization token, and cannot renew, extend, or create
 * authority. Hosts still authorize their own operations.</p>
 */
public final class EffectInvocation {
    private static final ThreadLocal<EffectInvocation> CURRENT = new ThreadLocal<>();
    private final String runId;
    private final String effectId;
    private final String operation;
    private final String leaseTokenFingerprint;
    private final int dispatchAttemptNo;
    private final int reconcileAttemptNo;
    private final Instant claimAuthorityTime;
    private final Instant leaseUntilAtClaim;
    private final Instant observedBeginInvocationAcceptedAt;

    private EffectInvocation(DurableStore.EffectClaim claim, Instant observedAt) {
        runId = claim.runId().value();
        effectId = claim.lease().effectId().toString();
        operation = claim.operation().name();
        leaseTokenFingerprint = fingerprint(claim.lease().token().toString());
        dispatchAttemptNo = claim.dispatchAttempts();
        reconcileAttemptNo = claim.reconcileAttempts();
        claimAuthorityTime = claim.authorityTime();
        leaseUntilAtClaim = claim.leaseUntil();
        observedBeginInvocationAcceptedAt = Objects
            .requireNonNull(observedAt, "observedAt")
            .truncatedTo(ChronoUnit.MICROS);
    }

    /**
     * Available while the current worker thread holds a successfully admitted native Effect
     * attempt scope, including synchronous failure settlement before that scope is closed.
     */
    public static Optional<EffectInvocation> current() {
        return Optional.ofNullable(CURRENT.get());
    }

    // Package-private: only the first-party worker can publish a captured native claim.
    static EffectInvocation enter(DurableStore.EffectClaim claim, Instant observedAt) {
        if (CURRENT.get() != null) {
            throw new IllegalStateException("A native Effect invocation is already active on this thread");
        }
        var observation = new EffectInvocation(Objects.requireNonNull(claim, "claim"), observedAt);
        CURRENT.set(observation);
        return observation;
    }

    static void exit(EffectInvocation invocation) {
        if (CURRENT.get() != invocation) {
            CURRENT.remove();
            throw new IllegalStateException("Native Effect invocation scope mismatch");
        }
        CURRENT.remove();
    }

    public String runId() {
        return runId;
    }

    public String effectId() {
        return effectId;
    }

    public String operation() {
        return operation;
    }

    public String leaseTokenFingerprint() {
        return leaseTokenFingerprint;
    }

    public int dispatchAttemptNo() {
        return dispatchAttemptNo;
    }

    public int reconcileAttemptNo() {
        return reconcileAttemptNo;
    }

    public Instant claimAuthorityTime() {
        return claimAuthorityTime;
    }

    public Instant leaseUntilAtClaim() {
        return leaseUntilAtClaim;
    }

    public Instant observedBeginInvocationAcceptedAt() {
        return observedBeginInvocationAcceptedAt;
    }

    private static String fingerprint(String token) {
        return Sha256.hexDigest(token.getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public String toString() {
        return "EffectInvocation[runId=" + runId + ", effectId=" + effectId + ", operation=" + operation + "]";
    }
}
