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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.when;
import com.alibaba.compileflow.durable.api.DurableProcessEngine.WorkerState;
import com.alibaba.compileflow.durable.runtime.observability.DurableRuntimeMetrics;
import com.alibaba.compileflow.durable.runtime.observability.DurableRuntimeMetrics.Operation;
import com.alibaba.compileflow.durable.runtime.observability.DurableRuntimeMetrics.Outcome;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicInteger;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mockito;
import org.slf4j.LoggerFactory;
import org.mockito.stubbing.Answer;

class DurableWorkerCoordinatorTest {
    @Test
    void pollWorkerDoesNotInheritStartupContext() throws Exception {
        InheritableThreadLocal<String> ambient = new InheritableThreadLocal<>();
        ambient.set("startup-context");
        AtomicReference<String> observed = new AtomicReference<>("not-run");
        CountDownLatch polled = new CountDownLatch(1);
        DurableTurnWorker turns = mock(DurableTurnWorker.class);
        when(turns.runOnce(any(Runnable.class))).thenAnswer(invocation -> {
            observed.set(ambient.get());
            polled.countDown();
            return false;
        });
        DurableWorkerCoordinator coordinator =
                coordinator(turns, mock(DurableEffectWorker.class), 1, 1, new DurableRuntimeMetrics());
        try {
            coordinator.start();
            assertThat(polled.await(2, TimeUnit.SECONDS)).isTrue();
            assertThat(observed.get()).isNull();
            assertThat(ambient.get()).isEqualTo("startup-context");
        } finally {
            coordinator.stop();
            ambient.remove();
        }
    }

    @Test
    void applicationErrorReleasesTheSlotAndSchedulesAnotherPoll() {
        List<Runnable> scheduled = new ArrayList<>();
        try (var construction = mockConstruction(ScheduledThreadPoolExecutor.class, (executor, context) -> {
            when(executor.schedule(any(Runnable.class), anyLong(), any(TimeUnit.class))).thenAnswer(invocation -> {
                scheduled.add(invocation.getArgument(0));
                return null;
            });
            when(executor.isTerminated()).thenReturn(true);
        })) {
            DurableTurnWorker turns = mock(DurableTurnWorker.class);
            when(turns.runOnce(any(Runnable.class))).thenThrow(new AssertionError("application assertion")).thenReturn(
                    false);
            DurableRuntimeMetrics metrics = new DurableRuntimeMetrics();
            DurableWorkerCoordinator coordinator = coordinator(turns, mock(DurableEffectWorker.class), 1, 1, metrics);
            coordinator.start();
            try {
                assertThat(construction.constructed()).hasSize(1);
                int initial = scheduled.size();
                scheduled.get(0).run();
                assertThat(scheduled).hasSize(initial + 1);
                assertThat(metrics.count(Operation.TURN, Outcome.FAULT)).isOne();
                assertThat(coordinator.workerHealthSnapshot().operations().get("turn"))
                    .containsEntry("state", "faulting")
                    .containsEntry("lastFailureType", "java.lang.AssertionError");
                scheduled.get(initial).run();
                Mockito.verify(turns, Mockito.times(2)).runOnce(any(Runnable.class));
                assertThat(coordinator.workerHealthSnapshot().operations().get("turn")).containsEntry("state", "healthy");
            } finally {
                coordinator.stop();
            }
        }
    }

    @Test
    void fatalVmFailureStopsAcquisitionAndReportsAnUnhealthyCoordinator() {
        List<Runnable> scheduled = new ArrayList<>();
        try (var construction = mockConstruction(ScheduledThreadPoolExecutor.class, (executor, context) -> {
            when(executor.schedule(any(Runnable.class), anyLong(), any(TimeUnit.class))).thenAnswer(invocation -> {
                scheduled.add(invocation.getArgument(0));
                return null;
            });
            when(executor.isTerminated()).thenReturn(true);
        })) {
            DurableTurnWorker turns = mock(DurableTurnWorker.class);
            OutOfMemoryError fatal = new OutOfMemoryError("synthetic VM failure");
            when(turns.runOnce(any(Runnable.class))).thenThrow(fatal);
            DurableWorkerCoordinator coordinator = coordinator(turns, mock(DurableEffectWorker.class), 1, 1);
            coordinator.start();
            try {
                int initial = scheduled.size();
                Assertions.assertThatThrownBy(scheduled.get(0)::run).isSameAs(fatal);
                assertThat(coordinator.workerState()).isEqualTo(WorkerState.STOPPED);
                assertThat(coordinator.workerHealthSnapshot().degraded()).isTrue();
                assertThat(scheduled).hasSize(initial);
                Mockito.verify(construction.constructed().get(0)).shutdown();
            } finally {
                coordinator.stop();
            }
        }
    }

    @Test
    void rejectedExpansionDoesNotSpinRetryingSubmission() {
        List<Runnable> scheduled = new ArrayList<>();
        AtomicBoolean reject = new AtomicBoolean();
        AtomicInteger rejections = new AtomicInteger();
        try (var construction = mockConstruction(ScheduledThreadPoolExecutor.class, (executor, context) -> {
            when(executor.schedule(any(Runnable.class), anyLong(), any(TimeUnit.class))).thenAnswer(invocation -> {
                if (reject.get()) {
                    if (rejections.incrementAndGet() > 1) {
                        throw new AssertionError("Rejected work must not be retried in a submission loop");
                    }
                    throw new RejectedExecutionException("stopping");
                }
                scheduled.add(invocation.getArgument(0));
                return null;
            });
            when(executor.isTerminated()).thenReturn(true);
        })) {
            DurableTurnWorker turns = mock(DurableTurnWorker.class);
            when(turns.runOnce(any(Runnable.class))).thenAnswer(invocation -> {
                invocation.<Runnable>getArgument(0).run();
                return true;
            });
            DurableWorkerCoordinator coordinator = coordinator(turns, mock(DurableEffectWorker.class), 4, 1);
            coordinator.start();
            try {
                assertThat(construction.constructed()).hasSize(1);
                reject.set(true);
                scheduled.get(0).run();
                assertThat(rejections).hasValue(1);
            } finally {
                coordinator.stop();
            }
        }
    }

    @Test
    void workerCannotSynchronouslyStopItsOwnCoordinator() throws Exception {
        DurableTurnWorker turns = mock(DurableTurnWorker.class);
        DurableWorkerCoordinator coordinator = coordinator(turns, mock(DurableEffectWorker.class), 1, 1);
        CountDownLatch attempted = new CountDownLatch(1);
        AtomicBoolean rejected = new AtomicBoolean();
        when(turns.runOnce(any(Runnable.class))).thenAnswer(ignored -> {
            try {
                coordinator.stop();
            } catch (IllegalStateException expected) {
                rejected.set(true);
            } finally {
                attempted.countDown();
            }
            return false;
        });
        coordinator.start();
        try {
            assertThat(attempted.await(2, TimeUnit.SECONDS)).isTrue();
            assertThat(rejected).isTrue();
            assertThat(coordinator.workerState()).isEqualTo(WorkerState.RUNNING);
        } finally {
            coordinator.stop();
        }
    }

    @Test
    void stopDuringClaimDrainsThatClaimWithoutAdmittingMoreSlots() throws Exception {
        CountDownLatch claiming = new CountDownLatch(1);
        CountDownLatch claimed = new CountDownLatch(1);
        AtomicInteger attempts = new AtomicInteger();
        AtomicBoolean completed = new AtomicBoolean();
        DurableTurnWorker turns = mock(DurableTurnWorker.class);
        when(turns.runOnce(any(Runnable.class))).thenAnswer(invocation -> {
            attempts.incrementAndGet();
            claiming.countDown();
            claimed.await(2, TimeUnit.SECONDS);
            invocation.<Runnable>getArgument(0).run();
            completed.set(true);
            return true;
        });
        DurableWorkerCoordinator coordinator = coordinator(turns, mock(DurableEffectWorker.class), 4, 1);
        assertThat(coordinator.workerState()).isEqualTo(WorkerState.STOPPED);
        coordinator.start();
        try {
            assertThat(claiming.await(2, TimeUnit.SECONDS)).isTrue();
            assertThat(coordinator.workerState()).isEqualTo(WorkerState.RUNNING);
            var stopped = coordinator.stopAsync().toCompletableFuture();
            assertThat(coordinator.workerState()).isEqualTo(WorkerState.STOPPING);
            assertThat(stopped.isDone()).isFalse();
            claimed.countDown();
            stopped.get(2, TimeUnit.SECONDS);
            assertThat(coordinator.workerState()).isEqualTo(WorkerState.STOPPED);
            assertThat(completed).isTrue();
            assertThat(attempts).hasValue(1);
        } finally {
            claimed.countDown();
            coordinator.stop();
        }
    }

    @Test
    void failedDrainThreadStartupCanBeRetried() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean completed = new AtomicBoolean();
        DurableTurnWorker turns = mock(DurableTurnWorker.class);
        when(turns.runOnce(any(Runnable.class))).thenAnswer(invocation -> {
            invocation.<Runnable>getArgument(0).run();
            entered.countDown();
            release.await();
            completed.set(true);
            return true;
        });
        DurableWorkerCoordinator coordinator = coordinator(turns, mock(DurableEffectWorker.class), 1, 1);
        coordinator.start();
        try {
            assertThat(entered.await(2, TimeUnit.SECONDS)).isTrue();
            OutOfMemoryError startupFailure = new OutOfMemoryError("synthetic drain thread startup failure");
            try (var construction = mockConstruction(Thread.class, (thread, context) -> {
                Mockito.doThrow(startupFailure).when(thread).start();
            })) {
                Assertions.assertThatThrownBy(coordinator::stopAsync).isSameAs(startupFailure);
                assertThat(construction.constructed()).hasSize(1);
            }
            release.countDown();
            Assertions
                .assertThatCode(() -> coordinator.stopAsync().toCompletableFuture().get(2, TimeUnit.SECONDS))
                .doesNotThrowAnyException();
            assertThat(completed).isTrue();
            assertThat(coordinator.workerState()).isEqualTo(WorkerState.STOPPED);
        } finally {
            release.countDown();
            coordinator.stop();
        }
    }

    @Test
    void failedDrainDiagnosticsCannotPreventPhysicalTermination() throws Exception {
        AtomicBoolean terminated = new AtomicBoolean();
        try (var construction = mockConstruction(ScheduledThreadPoolExecutor.class, (executor, context) -> {
            when(executor.isTerminated()).thenAnswer(ignored -> terminated.get());
            when(executor.awaitTermination(anyLong(), any(TimeUnit.class))).thenAnswer(invocation -> {
                if (invocation.<Long>getArgument(0) == Long.MAX_VALUE) {
                    terminated.set(true);
                    return true;
                }
                return false;
            });
        })) {
            DurableWorkerCoordinator coordinator = coordinator(mock(DurableTurnWorker.class),
                    mock(DurableEffectWorker.class), 1, 1, new DurableRuntimeMetrics(), Duration.ofMillis(50));
            coordinator.start();
            try (var logging = Mockito.mockStatic(LoggerFactory.class, Mockito.CALLS_REAL_METHODS)) {
                logging
                    .when(() -> LoggerFactory.getLogger(DurableWorkerCoordinator.class))
                    .thenThrow(new IllegalStateException("diagnostics unavailable"));
                coordinator.awaitStopped();
            }
            assertThat(terminated).isTrue();
            assertThat(coordinator.workerState()).isEqualTo(WorkerState.STOPPED);
            Mockito.verify(construction.constructed().get(0)).shutdownNow();
        }
    }

    @Test
    void diagnosticErrorCannotAbandonThePhysicalDrain() throws Exception {
        AtomicBoolean terminated = new AtomicBoolean();
        LinkageError diagnosticFailure = new LinkageError("diagnostics unavailable");
        try (var construction = mockConstruction(ScheduledThreadPoolExecutor.class, (executor, context) -> {
            when(executor.isTerminated()).thenAnswer(ignored -> terminated.get());
            when(executor.awaitTermination(anyLong(), any(TimeUnit.class))).thenAnswer(invocation -> {
                if (invocation.<Long>getArgument(0) == Long.MAX_VALUE) {
                    terminated.set(true);
                    return true;
                }
                return false;
            });
        })) {
            DurableWorkerCoordinator coordinator = coordinator(mock(DurableTurnWorker.class),
                    mock(DurableEffectWorker.class), 1, 1, new DurableRuntimeMetrics(), Duration.ofMillis(50));
            coordinator.start();
            assertThat(construction.constructed()).hasSize(1);
            try (var logging = Mockito.mockStatic(LoggerFactory.class, Mockito.CALLS_REAL_METHODS)) {
                logging
                    .when(() -> LoggerFactory.getLogger(DurableWorkerCoordinator.class))
                    .thenThrow(diagnosticFailure);
                assertThat(coordinator.awaitStopped()).contains(diagnosticFailure);
            }
            assertThat(terminated).isTrue();
            assertThat(coordinator.workerState()).isEqualTo(WorkerState.STOPPED);
        }
    }

    @Test
    void asynchronousDrainReportsAnErrorOnlyAfterPhysicalTermination() throws Exception {
        AtomicBoolean terminated = new AtomicBoolean();
        CountDownLatch awaitingExit = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        LinkageError shutdownFailure = new LinkageError("shutdown provider unavailable");
        try (var construction = mockConstruction(ScheduledThreadPoolExecutor.class, (executor, context) -> {
            when(executor.isTerminated()).thenAnswer(ignored -> terminated.get());
            when(executor.shutdownNow()).thenThrow(shutdownFailure);
            when(executor.awaitTermination(anyLong(), any(TimeUnit.class))).thenAnswer(invocation -> {
                if (invocation.<Long>getArgument(0) == Long.MAX_VALUE) {
                    awaitingExit.countDown();
                    if (!release.await(5, TimeUnit.SECONDS)) {
                        throw new AssertionError("Test did not release physical drain");
                    }
                    terminated.set(true);
                    return true;
                }
                return false;
            });
        })) {
            DurableWorkerCoordinator coordinator = coordinator(mock(DurableTurnWorker.class),
                    mock(DurableEffectWorker.class), 1, 1, new DurableRuntimeMetrics(), Duration.ofMillis(50));
            coordinator.start();
            assertThat(construction.constructed()).hasSize(1);
            try {
                var stopped = coordinator.stopAsync().toCompletableFuture();
                assertThat(awaitingExit.await(2, TimeUnit.SECONDS)).isTrue();
                assertThat(stopped).isNotDone();
                assertThat(coordinator.workerState()).isEqualTo(WorkerState.STOPPING);
                release.countDown();
                Assertions
                    .assertThatThrownBy(() -> stopped.get(2, TimeUnit.SECONDS))
                    .isInstanceOf(java.util.concurrent.ExecutionException.class)
                    .hasCause(shutdownFailure);
                assertThat(coordinator.workerState()).isEqualTo(WorkerState.STOPPED);
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void jitterSupportsTheLargestRepresentableDelay() {
        for (int attempt = 0; attempt < 100; attempt++) {
            assertThat(DurableWorkerCoordinator.equalJitter(Long.MAX_VALUE)).isBetween(Long.MAX_VALUE / 2,
                    Long.MAX_VALUE);
        }
        assertThat(DurableWorkerCoordinator.equalJitter(1)).isEqualTo(1);
    }

    @Test
    void rejectsInvalidLifecycleConfigurationAtConstruction() {
        assertThatIllegalArgumentException().isThrownBy(() -> coordinator(0, Duration.ofMillis(5)));
        assertThatIllegalArgumentException().isThrownBy(() -> coordinator(1, Duration.ZERO));
        assertThatIllegalArgumentException().isThrownBy(() -> coordinator(1, Duration.ofSeconds(Long.MAX_VALUE)));
    }

    @Test
    void idleDatabaseAcquisitionDoesNotScaleWithExecutionCapacity() throws Exception {
        AtomicInteger turnPolls = new AtomicInteger();
        AtomicInteger effectPolls = new AtomicInteger();
        AtomicInteger recoveryPolls = new AtomicInteger();
        DurableTurnWorker turns = mock(DurableTurnWorker.class);
        DurableEffectWorker effects = mock(DurableEffectWorker.class);
        when(turns.runOnce(any(Runnable.class))).thenAnswer(ignored -> {
            turnPolls.incrementAndGet();
            return false;
        });
        when(effects.runOnce(any(DurableStore.EffectOperation.class), any(Runnable.class))).thenAnswer(ignored -> {
            if (ignored.getArgument(0) == DurableStore.EffectOperation.DISPATCH) {
                effectPolls.incrementAndGet();
            } else {
                recoveryPolls.incrementAndGet();
            }
            return false;
        });
        DurableWorkerCoordinator coordinator = coordinator(turns, effects, 32, 32);

        coordinator.start();
        try {
            assertThat(awaitAtLeast(turnPolls, 2, Duration.ofSeconds(1))).isTrue();
            assertThat(awaitAtLeast(effectPolls, 2, Duration.ofSeconds(1))).isTrue();
            assertThat(awaitAtLeast(recoveryPolls, 2, Duration.ofSeconds(1))).isTrue();
            TimeUnit.MILLISECONDS.sleep(100);
            assertThat(turnPolls.get()).isLessThan(16);
            assertThat(effectPolls.get()).isLessThan(16);
            assertThat(recoveryPolls.get()).isLessThan(16);
        } finally {
            coordinator.stop();
        }
    }

    @ParameterizedTest
    @CsvSource({"TURN,false,4", "EFFECT_DISPATCH,false,4", "EFFECT_RECOVERY,false,4", "OUTBOX,false,4", "TURN,true,4",
            "EFFECT_DISPATCH,true,4", "EFFECT_RECOVERY,true,4", "OUTBOX,true,4", "TURN,false,1",
            "EFFECT_DISPATCH,true,1",
            "EFFECT_RECOVERY,true,1", "OUTBOX,false,1"})
    void availableWorkExpandsToConfiguredExecutionCapacity(String kind, boolean initiallyIdle, int capacity)
            throws Exception {
        AtomicBoolean available = new AtomicBoolean(!initiallyIdle);
        AtomicInteger emptyPolls = new AtomicInteger();
        AtomicInteger active = new AtomicInteger();
        AtomicInteger maximum = new AtomicInteger();
        CountDownLatch expanded = new CountDownLatch(capacity);
        CountDownLatch release = new CountDownLatch(1);
        Answer<Boolean> work =
                invocation -> {
            if (!available.get()) {
                emptyPolls.incrementAndGet();
                return false;
            }
            invocation.<Runnable>getArgument(invocation.getArguments().length - 1).run();
            int current = active.incrementAndGet();
            maximum.accumulateAndGet(current, Math::max);
            expanded.countDown();
            try {
                release.await();
            } finally {
                active.decrementAndGet();
            }
            return true;
        };
        DurableTurnWorker turns = mock(DurableTurnWorker.class);
        DurableEffectWorker effects = mock(DurableEffectWorker.class);
        DurableOutboxPublisher outbox = mock(DurableOutboxPublisher.class);
        switch (kind) {
            case "TURN" -> when(turns.runOnce(any(Runnable.class))).thenAnswer(work);
            case "EFFECT_DISPATCH" -> when(effects.runOnce(Mockito.eq(DurableStore.EffectOperation.DISPATCH),
                    any(Runnable.class)))
                .thenAnswer(work);
            case "EFFECT_RECOVERY" -> when(effects.runOnce(Mockito.eq(DurableStore.EffectOperation.RECONCILE),
                    any(Runnable.class)))
                .thenAnswer(work);
            case "OUTBOX" -> when(outbox.runOnce(any(Runnable.class))).thenAnswer(work);
            default -> throw new AssertionError(kind);
        }
        DurableWorkerCoordinator coordinator = new DurableWorkerCoordinator(mock(DurableStore.class), turns, effects,
                Optional.of(outbox), Optional.empty(), Duration.ofMillis(5), Duration.ofHours(1), Duration.ofHours(1),
                10, capacity, capacity, capacity, capacity, new DurableRuntimeMetrics(), Duration.ofSeconds(2));

        coordinator.start();
        try {
            if (initiallyIdle) {
                assertThat(awaitAtLeast(emptyPolls, 4, Duration.ofSeconds(2))).isTrue();
                available.set(true);
            }
            assertThat(expanded.await(2, TimeUnit.SECONDS)).isTrue();
            assertThat(maximum.get()).isEqualTo(capacity);
        } finally {
            available.set(false);
            release.countDown();
            coordinator.stop();
        }
    }

    @Test
    void spareCapacityKeepsPollingWhileAnEarlierBusinessCallRemainsBlocked() throws Exception {
        AtomicInteger available = new AtomicInteger(1);
        AtomicInteger emptyPolls = new AtomicInteger();
        CountDownLatch firstEntered = new CountDownLatch(1);
        CountDownLatch secondEntered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger entered = new AtomicInteger();
        DurableTurnWorker turns = mock(DurableTurnWorker.class);
        when(turns.runOnce(any(Runnable.class))).thenAnswer(invocation -> {
            if (available.getAndUpdate(value -> Math.max(0, value - 1)) == 0) {
                emptyPolls.incrementAndGet();
                return false;
            }
            invocation.<Runnable>getArgument(0).run();
            if (entered.incrementAndGet() == 1) {
                firstEntered.countDown();
            } else {
                secondEntered.countDown();
            }
            release.await();
            return true;
        });
        DurableWorkerCoordinator coordinator = coordinator(turns, mock(DurableEffectWorker.class), 4, 1);
        coordinator.start();
        try {
            assertThat(firstEntered.await(2, TimeUnit.SECONDS)).isTrue();
            assertThat(awaitAtLeast(emptyPolls, 4, Duration.ofSeconds(2))).isTrue();
            available.incrementAndGet();
            assertThat(secondEntered.await(2, TimeUnit.SECONDS)).isTrue();
            assertThat(release.getCount()).isOne();
        } finally {
            release.countDown();
            coordinator.stop();
        }
    }

    @Test
    void claimAndCompletionShareOneAlreadyReadyProbe() {
        List<Runnable> scheduled = new ArrayList<>();
        try (var construction = mockConstruction(ScheduledThreadPoolExecutor.class, (executor, context) -> {
            when(executor.schedule(any(Runnable.class), anyLong(), any(TimeUnit.class))).thenAnswer(invocation -> {
                scheduled.add(invocation.getArgument(0));
                return mock(ScheduledFuture.class);
            });
            when(executor.isTerminated()).thenReturn(true);
        })) {
            DurableTurnWorker turns = mock(DurableTurnWorker.class);
            when(turns.runOnce(any(Runnable.class))).thenAnswer(invocation -> {
                invocation.<Runnable>getArgument(0).run();
                return true;
            });
            DurableWorkerCoordinator coordinator = coordinator(turns, mock(DurableEffectWorker.class), 4, 1);
            coordinator.start();
            try {
                assertThat(construction.constructed()).hasSize(1);
                int initial = scheduled.size();
                scheduled.get(0).run();
                // Claim and completion agree that the same already-ready probe should run.
                assertThat(scheduled).hasSize(initial + 1);
                scheduled.get(initial).run();
                Mockito.verify(turns, Mockito.times(2)).runOnce(any(Runnable.class));
            } finally {
                coordinator.stop();
            }
        }
    }

    @Test
    void persistentUnexpectedWorkerFaultsBecomeOperationallyVisible() throws Exception {
        DurableTurnWorker turns = mock(DurableTurnWorker.class);
        when(turns.runOnce(any(Runnable.class))).thenThrow(new IllegalStateException("secret-process-state"));
        DurableEffectWorker effects = mock(DurableEffectWorker.class);
        when(effects.runOnce(any(DurableStore.EffectOperation.class), any(Runnable.class))).thenReturn(false);
        DurableRuntimeMetrics metrics = new DurableRuntimeMetrics();
        DurableWorkerCoordinator coordinator = coordinator(turns, effects, 1, 1, metrics);

        coordinator.start();
        try {
            assertThat(awaitDegraded(coordinator, Duration.ofSeconds(2))).isTrue();
            assertThat(metrics.count(Operation.TURN, Outcome.FAULT)).isGreaterThanOrEqualTo(3L);
            assertThat(coordinator.workerHealthSnapshot().operations().get("turn"))
                .containsEntry("state", "faulting")
                .doesNotContainValue("secret-process-state");
        } finally {
            coordinator.stop();
        }
    }

    @Test
    void recoveryFaultsAreReportedInTheirOwnLane() throws Exception {
        DurableEffectWorker effects = mock(DurableEffectWorker.class);
        when(effects.runOnce(Mockito.eq(DurableStore.EffectOperation.RECONCILE), any(Runnable.class)))
            .thenThrow(new IllegalStateException("recovery store unavailable"));
        DurableRuntimeMetrics metrics = new DurableRuntimeMetrics();
        DurableWorkerCoordinator coordinator = coordinator(mock(DurableTurnWorker.class), effects, 1, 1, metrics);
        coordinator.start();
        try {
            assertThat(awaitDegraded(coordinator, Duration.ofSeconds(2))).isTrue();
            assertThat(metrics.count(Operation.EFFECT_RECONCILE, Outcome.FAULT)).isGreaterThanOrEqualTo(3L);
            assertThat(metrics.count(Operation.EFFECT_DISPATCH, Outcome.FAULT)).isZero();
            assertThat(coordinator.workerHealthSnapshot().operations().get("effect_reconcile")).containsEntry("state",
                    "faulting");
            assertThat(coordinator.workerHealthSnapshot().operations().get("effect_dispatch")).containsEntry("state",
                    "healthy");
        } finally {
            coordinator.stop();
        }
    }

    @Test
    void gracefulStopDrainsInFlightWorkWithoutInterruptingIt() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch stopped = new CountDownLatch(1);
        AtomicBoolean interrupted = new AtomicBoolean(false);
        DurableTurnWorker turns = mock(DurableTurnWorker.class);
        when(turns.runOnce(any(Runnable.class))).thenAnswer(ignored -> {
            entered.countDown();
            try {
                release.await();
            } catch (InterruptedException failure) {
                interrupted.set(true);
                Thread.currentThread().interrupt();
            }
            return false;
        });
        DurableEffectWorker effects = mock(DurableEffectWorker.class);
        when(effects.runOnce(any(DurableStore.EffectOperation.class), any(Runnable.class))).thenReturn(false);
        DurableWorkerCoordinator coordinator = coordinator(turns, effects, 1, 1);

        coordinator.start();
        Thread stopper = new Thread(() -> {
            coordinator.stop();
            stopped.countDown();
        }, "durable-worker-stop-test");
        try {
            assertThat(entered.await(2, TimeUnit.SECONDS)).isTrue();
            stopper.start();
            assertThat(awaitStopRequested(coordinator, Duration.ofSeconds(2))).isTrue();
            assertThat(stopped.await(100, TimeUnit.MILLISECONDS)).isFalse();
            assertThat(interrupted).isFalse();
            assertThatIllegalStateException().isThrownBy(coordinator::start).withMessageContaining("still stopping");

            release.countDown();
            assertThat(stopped.await(2, TimeUnit.SECONDS)).isTrue();
            assertThat(interrupted).isFalse();
            coordinator.start();
            assertThat(coordinator.workerState()).isEqualTo(WorkerState.RUNNING);
        } finally {
            release.countDown();
            stopper.join(2_000L);
            coordinator.stop();
        }
    }

    @Test
    void configuredStopBudgetBoundsUncooperativeWorkAndPreventsOverlappingRestart() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        DurableTurnWorker turns = mock(DurableTurnWorker.class);
        when(turns.runOnce(any(Runnable.class))).thenAnswer(ignored -> {
            entered.countDown();
            while (release.getCount() != 0L) {
                try {
                    release.await();
                } catch (InterruptedException expected) {
                    interrupted.countDown();
                }
            }
            return false;
        });
        DurableWorkerCoordinator coordinator = coordinator(turns, mock(DurableEffectWorker.class), 1, 1,
                new DurableRuntimeMetrics(), Duration.ofMillis(50));
        coordinator.start();
        try {
            assertThat(entered.await(2, TimeUnit.SECONDS)).isTrue();
            long started = System.nanoTime();
            assertThatIllegalStateException().isThrownBy(coordinator::stop).withMessageContaining("shutdown budget");
            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(1));
            assertThat(interrupted.await(2, TimeUnit.SECONDS)).isTrue();
            assertThat(coordinator.workerState()).isEqualTo(WorkerState.STOPPING);
            assertThatIllegalStateException().isThrownBy(coordinator::start).withMessageContaining("still stopping");
        } finally {
            release.countDown();
            coordinator.stop();
        }
        coordinator.start();
        coordinator.stop();
    }

    private static DurableWorkerCoordinator coordinator(DurableTurnWorker turns, DurableEffectWorker effects,
            int turnCapacity, int effectCapacity) {
        return coordinator(turns, effects, turnCapacity, effectCapacity, new DurableRuntimeMetrics());
    }

    private static DurableWorkerCoordinator coordinator(DurableTurnWorker turns, DurableEffectWorker effects,
            int turnCapacity, int effectCapacity, DurableRuntimeMetrics metrics) {
        return coordinator(turns, effects, turnCapacity, effectCapacity, metrics, Duration.ofSeconds(2));
    }

    private static DurableWorkerCoordinator coordinator(DurableTurnWorker turns, DurableEffectWorker effects,
            int turnCapacity, int effectCapacity, DurableRuntimeMetrics metrics, Duration shutdownTimeout) {
        return new DurableWorkerCoordinator(mock(DurableStore.class), turns, effects, Optional.empty(), Optional.empty(),
                Duration.ofMillis(5), Duration.ofHours(1), Duration.ofHours(1), 10, turnCapacity, effectCapacity, 1, 1,
                metrics, shutdownTimeout);
    }

    private static DurableWorkerCoordinator coordinator(int turnCapacity, Duration idlePollDelay) {
        return new DurableWorkerCoordinator(mock(DurableStore.class), mock(DurableTurnWorker.class),
                mock(DurableEffectWorker.class), Optional.empty(), Optional.empty(), idlePollDelay, Duration.ofHours(1),
                Duration.ofHours(1), 10, turnCapacity, 1, 1, 1, new DurableRuntimeMetrics(), Duration.ofSeconds(2));
    }

    private static boolean awaitAtLeast(AtomicInteger value, int expected, Duration timeout) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (value.get() >= expected) {
                return true;
            }
            TimeUnit.MILLISECONDS.sleep(1);
        }
        return value.get() >= expected;
    }

    private static boolean awaitDegraded(DurableWorkerCoordinator coordinator, Duration timeout)
            throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (coordinator.workerHealthSnapshot().degraded()) {
                return true;
            }
            TimeUnit.MILLISECONDS.sleep(1);
        }
        return coordinator.workerHealthSnapshot().degraded();
    }

    private static boolean awaitStopRequested(DurableWorkerCoordinator coordinator, Duration timeout)
            throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (coordinator.workerState() != WorkerState.RUNNING) {
                return true;
            }
            TimeUnit.MILLISECONDS.sleep(1);
        }
        return coordinator.workerState() != WorkerState.RUNNING;
    }
}
