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
package com.alibaba.compileflow.deploy.runtime.routing;

import com.alibaba.compileflow.common.diagnostics.BestEffortLogging;
import com.alibaba.compileflow.common.text.UnicodeText;
import com.alibaba.compileflow.common.lifecycle.OperationGate;
import com.alibaba.compileflow.deploy.protocol.RoutingStateKeys;
import com.alibaba.compileflow.deploy.protocol.RoutingStateCodec;
import com.alibaba.compileflow.deploy.protocol.RoutingStateUpdate;
import com.alibaba.compileflow.deploy.spi.projection.DeploymentProjectionStore;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Routing-state subscriber backed by a deployment projection store.
 *
 * <p>Restart requires callbacks from the previous subscription to finish. Delayed notifications
 * remain bound to the subscription that received them.
 *
 * @author yusu
 */
public final class ProjectionStoreRoutingStateSubscriber implements DesiredRoutingStateSubscriber {
    private static final Logger LOGGER = LoggerFactory.getLogger(ProjectionStoreRoutingStateSubscriber.class);
    private final DeploymentProjectionStore projectionStore;
    private final List<String> stateKeys;
    private final Duration operationTimeout;
    private final ProjectionStoreSubscriptionManager subscriptions;
    private final Map<String, KeyState> keyStates = new ConcurrentHashMap<>();
    private final AtomicBoolean started = new AtomicBoolean(false);
    private final ReentrantReadWriteLock lifecycleLock = new ReentrantReadWriteLock();
    private volatile OperationGate callbackGate = new OperationGate("DesiredRoutingStateSubscriber callbacks");
    private volatile Consumer<DesiredRoutingState> onDesiredState = ignored -> {};
    private boolean closed;

    public ProjectionStoreRoutingStateSubscriber(DeploymentProjectionStore projectionStore, List<String> stateKeys,
            Duration operationTimeout) {
        this.projectionStore = Objects.requireNonNull(projectionStore, "projectionStore");
        List<String> configuredKeys = Objects.requireNonNull(stateKeys, "stateKeys");
        if (configuredKeys.isEmpty()) {
            throw new IllegalArgumentException("stateKeys must contain at least one routing state key");
        }
        LinkedHashSet<String> validatedKeys = new LinkedHashSet<>();
        for (String key : configuredKeys) {
            String validatedKey = Objects.requireNonNull(key, "state key");
            if (validatedKey.isBlank()
                    || !validatedKey.equals(UnicodeText.strip(UnicodeText.requireUnicode(validatedKey, "state key")))) {
                throw new IllegalArgumentException("state keys must be non-blank and trimmed");
            }
            validatedKeys.add(validatedKey);
        }
        this.stateKeys = Collections.unmodifiableList(new ArrayList<>(validatedKeys));
        this.operationTimeout = Objects.requireNonNull(operationTimeout, "operationTimeout");
        if (operationTimeout.isZero() || operationTimeout.isNegative()) {
            throw new IllegalArgumentException("operationTimeout must be positive");
        }
        this.subscriptions = new ProjectionStoreSubscriptionManager(projectionStore, operationTimeout);
    }

    @Override
    public void start(Consumer<DesiredRoutingState> onDesiredState) {
        Consumer<DesiredRoutingState> callback = Objects.requireNonNull(onDesiredState, "onDesiredState");
        rejectCallbackLifecycle(callbackGate, "started");
        Lock startLock = lifecycleLock.writeLock();
        startLock.lock();
        try {
            if (closed) {
                throw new IllegalStateException("DesiredRoutingStateSubscriber is closed");
            }
            if (started.get()) {
                return;
            }
            if (callbackGate.activeOperations() != 0L) {
                throw new IllegalStateException("Previous routing state callbacks are still draining");
            }
            keyStates.clear();
            OperationGate callbacks = new OperationGate("DesiredRoutingStateSubscriber callbacks");
            callbackGate = callbacks;
            this.onDesiredState = callback;
            started.set(true);

            try {
                StartupUpdateBuffer startupUpdates = new StartupUpdateBuffer(callbacks);
                List<ValidatedUpdate> initialUpdates = new ArrayList<>();
                for (String key : stateKeys) {
                    if (!started.get()) {
                        throw new IllegalStateException("DesiredRoutingStateSubscriber stopped during startup");
                    }
                    subscriptions.ensureSubscribed(key, (updatedKey, content) -> {
                        if (!key.equals(updatedKey)) {
                            BestEffortLogging.run(() -> LOGGER.warn("Ignoring routing state callback for an "
                                    + "unexpected key: subscribedKey={}", key));
                        } else if (started.get()) {
                            startupUpdates.accept(updatedKey, content);
                        }
                    });
                    String initial = projectionStore.read(key, operationTimeout);
                    ValidatedUpdate initialUpdate = validate(key, initial, UpdatePhase.INITIAL_SNAPSHOT);
                    if (initialUpdate != null) {
                        initialUpdates.add(initialUpdate);
                    }
                }
                List<ValidatedUpdate> bufferedUpdates = startupUpdates.activate();
                for (ValidatedUpdate initialUpdate : initialUpdates) {
                    emit(initialUpdate, UpdatePhase.INITIAL_SNAPSHOT, callbacks);
                }
                for (ValidatedUpdate bufferedUpdate : bufferedUpdates) {
                    emit(bufferedUpdate, UpdatePhase.INITIAL_SNAPSHOT, callbacks);
                }
            } catch (Exception | Error failure) {
                boolean interrupted = failure instanceof InterruptedException || Thread
                            .currentThread()
                            .isInterrupted();
                started.set(false);
                try {
                    closeSubscriptions(callbackGate, false);
                } catch (RuntimeException | Error cleanupFailure) {
                    if (failure != cleanupFailure) {
                        failure.addSuppressed(cleanupFailure);
                    }
                } finally {
                    if (interrupted) {
                        Thread.currentThread().interrupt();
                    }
                }
                if (failure instanceof Error error) {
                    throw error;
                }
                throw new IllegalStateException("Failed to initialize routing state subscriptions", failure);
            }
            BestEffortLogging.run(() -> LOGGER.info("DesiredRoutingStateSubscriber started: keys={}", stateKeys.size()));
        } finally {
            startLock.unlock();
        }
    }

    @Override
    public void requireLifecycleTransitionAllowed() {
        rejectCallbackLifecycle(callbackGate, "changed");
    }

    @Override
    public void stop() {
        rejectCallbackLifecycle(callbackGate, "stopped");
        Lock stopLock = lifecycleLock.writeLock();
        stopLock.lock();
        try {
            OperationGate callbacks = callbackGate;
            if (!started.compareAndSet(true, false)) {
                return;
            }
            closeSubscriptions(callbacks, false);
            BestEffortLogging.run(() -> LOGGER.info("DesiredRoutingStateSubscriber stopped."));
        } finally {
            stopLock.unlock();
        }
    }

    @Override
    public void close() {
        rejectCallbackLifecycle(callbackGate, "closed");
        Lock closeLock = lifecycleLock.writeLock();
        closeLock.lock();
        try {
            OperationGate callbacks = callbackGate;
            if (closed) {
                return;
            }
            closed = true;
            started.set(false);
            closeSubscriptions(callbacks, true);
            BestEffortLogging.run(() -> LOGGER.info("DesiredRoutingStateSubscriber closed."));
        } finally {
            closeLock.unlock();
        }
    }

    private void closeSubscriptions(OperationGate callbacks, boolean terminate) {
        Throwable failure = null;
        try {
            closeCallbackGate(callbacks, operationTimeout);
        } catch (RuntimeException | Error closeFailure) {
            failure = closeFailure;
        }
        try {
            if (terminate) {
                subscriptions.close();
            } else {
                subscriptions.closeAll();
            }
        } catch (RuntimeException | Error closeFailure) {
            if (failure == null) {
                failure = closeFailure;
            } else if (failure != closeFailure) {
                failure.addSuppressed(closeFailure);
            }
        } finally {
            keyStates.clear();
        }
        if (failure instanceof RuntimeException runtimeFailure) {
            throw runtimeFailure;
        }
        if (failure instanceof Error fatalFailure) {
            throw fatalFailure;
        }
    }

    private ValidatedUpdate validate(String key, String json, UpdatePhase phase) {
        if (json == null) {
            return null;
        }
        String stateKey = key;
        if (stateKey == null || stateKey.isBlank()) {
            BestEffortLogging.run(() -> LOGGER.warn("Ignoring routing state payload with a blank key"));
            return null;
        }
        RoutingStateUpdate routingStateUpdate;
        try {
            routingStateUpdate = RoutingStateCodec.parse(json);
        } catch (Exception failure) {
            if (phase.failFast()) {
                throw new IllegalStateException("Initial routing state payload is invalid: key=" + stateKey, failure);
            }
            BestEffortLogging.run(() -> LOGGER.warn("Ignoring invalid routing state update and retaining the last valid route: key={} "
                    + "failureType={}", stateKey, failure.getClass().getName()));
            return null;
        }
        if (!RoutingStateKeys.matchesAliasState(stateKey, routingStateUpdate.getNamespace(),
                routingStateUpdate.getCode(), routingStateUpdate.getAlias())) {
            IllegalArgumentException mismatch =
                    new IllegalArgumentException("Routing key and payload identity do not match");
            if (phase.failFast()) {
                throw new IllegalStateException("Initial routing state payload identity is invalid: key=" + stateKey,
                        mismatch);
            }
            BestEffortLogging.run(() -> LOGGER.warn("Ignoring routing state update whose payload identity does not "
                    + "match its key: key={}", stateKey));
            return null;
        }
        return new ValidatedUpdate(stateKey, routingStateUpdate);
    }

    private void emit(ValidatedUpdate update, UpdatePhase phase, OperationGate callbacks) {
        try {
            callbacks.enter();
        } catch (IllegalStateException closing) {
            return;
        }
        try {
            if (!started.get()) {
                return;
            }
            String stateKey = update.key();
            RoutingStateUpdate routingStateUpdate = update.state();
            KeyState keyState = keyStates.computeIfAbsent(stateKey, ignored -> new KeyState());
            synchronized (keyState) {
                try {
                    if (!started.get()) {
                        return;
                    }
                    if (shouldIgnoreAsStale(keyState.accepted, update)) {
                        return;
                    }

                    ValidatedUpdate inFlight = keyState.inFlight;
                    if (inFlight != null) {
                        rejectConflictingRevision(inFlight, update);
                        // Only synchronous reentry can observe an admission while holding this key's monitor.
                        if (routingStateUpdate.getAliasRevision() <= inFlight.state().getAliasRevision()) {
                            return;
                        }
                    }
                    keyState.inFlight = update;
                    try {
                        onDesiredState.accept(DesiredRoutingState.from(routingStateUpdate));
                        // A synchronous callback may have admitted a newer revision before returning.
                        if (keyState.accepted == null
                                || keyState.accepted.state().getAliasRevision() < routingStateUpdate.getAliasRevision()) {
                            keyState.accepted = update;
                        }
                    } finally {
                        // Failed admissions must remain retryable after this callback stack unwinds.
                        keyState.inFlight = inFlight;
                    }
                } catch (Exception failure) {
                    if (phase.failFast()) {
                        throw new IllegalStateException("Failed to apply routing state during startup: key=" + stateKey
                                + " revision=" + routingStateUpdate.getAliasRevision(), failure);
                    }
                    BestEffortLogging.run(() -> LOGGER.warn("Failed to apply routing state update: key={} revision={}"
                            + " failureType={}", stateKey, routingStateUpdate.getAliasRevision(),
                            failure.getClass().getName()));
                }
            }
        } finally {
            callbacks.exit();
        }
    }

    private static void closeCallbackGate(OperationGate callbacks, Duration timeout) {
        OperationGate.DrainResult drain = callbacks.beginCloseAndAwaitDrained(timeout);
        if (!drain.cleanupOwner()) {
            return;
        }
        try {
            if (drain != OperationGate.DrainResult.DRAINED) {
                BestEffortLogging.run(() -> LOGGER.warn("Routing state callbacks did not drain before cleanup: "
                        + "result={}, active={}", drain, callbacks.activeOperations()));
            }
        } finally {
            callbacks.finishClose();
        }
    }

    private static void rejectCallbackLifecycle(OperationGate callbacks, String operation) {
        if (callbacks.isEnteredByCurrentThread()) {
            throw new IllegalStateException(
                    "DesiredRoutingStateSubscriber cannot be " + operation + " from its callback");
        }
    }

    private static boolean shouldIgnoreAsStale(ValidatedUpdate accepted, ValidatedUpdate update) {
        if (accepted == null) {
            return false;
        }
        rejectConflictingRevision(accepted, update);
        // Admission does not certify convergence; an identical revision may need to retry a failed installation.
        return update.state().getAliasRevision() < accepted.state().getAliasRevision();
    }

    private static void rejectConflictingRevision(ValidatedUpdate previous, ValidatedUpdate next) {
        if (previous.state().getAliasRevision() == next.state().getAliasRevision()
                && !sameState(previous.state(), next.state())) {
            throw new IllegalArgumentException(
                    "Conflicting routing payloads for the same revision: key=" + next.key() + " revision="
                    + next.state().getAliasRevision());
        }
    }

    private static boolean sameState(RoutingStateUpdate first, RoutingStateUpdate second) {
        // JSON object member order does not change the targeting configuration.
        return first.getNamespace().equals(second.getNamespace()) && first.getCode().equals(second.getCode())
                && first.getAlias().equals(second.getAlias())
                && Objects.equals(first.getStableVersion(), second.getStableVersion())
                && Objects.equals(first.getCandidateVersion(), second.getCandidateVersion())
                && first.getCandidateWeightBps() == second.getCandidateWeightBps()
                && Objects.equals(first.getTargeting(), second.getTargeting())
                && first.isDeleted() == second.isDeleted() && first.getAliasRevision() == second.getAliasRevision()
                && first.getActor().equals(second.getActor()) && first.getUpdatedAt() == second.getUpdatedAt();
    }

    // Both revisions are owned by this key's monitor. A detached callback from
    // a stopped subscription cannot repopulate the map after lifecycle cleanup.
    private static final class KeyState {
        private ValidatedUpdate accepted;
        private ValidatedUpdate inFlight;
    }

    private record ValidatedUpdate(String key, RoutingStateUpdate state) {}

    private enum UpdatePhase {
        INITIAL_SNAPSHOT,
        LIVE_UPDATE;
        private boolean failFast() {
            return this == INITIAL_SNAPSHOT;
        }
    }

    private final class StartupUpdateBuffer {
        private final Map<String, ValidatedUpdate> updates = new LinkedHashMap<>();
        private final OperationGate callbacks;
        private boolean buffering = true;

        private StartupUpdateBuffer(OperationGate callbacks) {
            this.callbacks = callbacks;
        }

        void accept(String key, String content) {
            ValidatedUpdate update = validate(key, content, UpdatePhase.LIVE_UPDATE);
            if (update == null) {
                return;
            }
            synchronized (this) {
                if (buffering) {
                    ValidatedUpdate previous = updates.get(key);
                    if (previous != null) {
                        try {
                            rejectConflictingRevision(previous, update);
                        } catch (IllegalArgumentException conflict) {
                            BestEffortLogging.run(() -> LOGGER.warn("Ignoring conflicting routing state callback: "
                                    + "failureType={}", conflict.getClass().getName()));
                            return;
                        }
                    }
                    if (previous == null || update.state().getAliasRevision() > previous.state().getAliasRevision()) {
                        updates.put(key, update);
                    }
                    return;
                }
            }
            if (started.get()) {
                emit(update, UpdatePhase.LIVE_UPDATE, callbacks);
            }
        }

        synchronized List<ValidatedUpdate> activate() {
            buffering = false;
            List<ValidatedUpdate> buffered = List.copyOf(updates.values());
            updates.clear();
            return buffered;
        }
    }
}
