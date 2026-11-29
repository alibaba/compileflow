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
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.alibaba.compileflow.durable.runtime.observability.DurableRuntimeMetrics;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.mockito.MockedConstruction;

class DurableWorkSignalTest {
    @Test
    void wakesAnIdleLaneWithoutAccumulatingHintsOrReplayingTheCancelledProbe() {
        try (Fixture fixture = new Fixture(1)) {
            fixture.tasks.get(0).work().run();
            ScheduledTask idle = fixture.last();
            assertThat(idle.delayNanos()).isPositive();
            int before = fixture.tasks.size();

            for (int i = 0; i < 1_000; i++) {
                fixture.coordinator.signalWork();
            }

            assertThat(fixture.tasks).hasSize(before + 1);
            ScheduledTask wake = fixture.last();
            assertThat(wake.delayNanos()).isZero();
            verify(idle.future()).cancel(false);
            // A cancelled task may already be waiting for the lane monitor.
            idle.work().run();
            verify(fixture.turns).runOnce(any(Runnable.class));
            wake.work().run();
            verify(fixture.turns, times(2)).runOnce(any(Runnable.class));
            assertThat(fixture.last().delayNanos()).isPositive();
        }
    }

    @Test
    void aSignalDuringAnEmptyClaimSurvivesSaturationUntilTheSlotIsReleased() {
        try (Fixture fixture = new Fixture(1)) {
            when(fixture.turns.runOnce(any(Runnable.class)))
                .thenAnswer(ignored -> {
                    int before = fixture.tasks.size();
                    fixture.coordinator.signalWork();
                    assertThat(fixture.tasks).hasSize(before);
                    assertThat(fixture.coordinator.workerHealthSnapshot().operations().get("turn"))
                        .containsEntry("inFlight", 1)
                        .containsEntry("available", 0);
                    return false;
                })
                .thenReturn(false);

            fixture.tasks.get(0).work().run();

            ScheduledTask retry = fixture.last();
            assertThat(retry.delayNanos()).isZero();
            retry.work().run();
            verify(fixture.turns, times(2)).runOnce(any(Runnable.class));
            assertThat(fixture.last().delayNanos()).isPositive();
        }
    }

    @Test
    void completionDoesNotPostponeOrReplaceAnAlreadyReadyProbe() {
        try (Fixture fixture = new Fixture(2)) {
            when(fixture.turns.runOnce(any(Runnable.class))).thenAnswer(ignored -> {
                fixture.coordinator.signalWork();
                return false;
            });
            int before = fixture.tasks.size();

            fixture.tasks.get(0).work().run();

            assertThat(fixture.tasks).hasSize(before + 1);
            assertThat(fixture.last().delayNanos()).isZero();
            assertThat(fixture.coordinator.workerHealthSnapshot().operations().get("turn"))
                .containsEntry("inFlight", 0)
                .containsEntry("available", 2);
        }
    }

    @Test
    void stoppedWorkersIgnoreHintsAndRestartUsesOnlyItsNewLanes() {
        try (Fixture fixture = new Fixture(1)) {
            fixture.tasks.get(0).work().run();
            fixture.coordinator.stop();
            int stopped = fixture.tasks.size();
            fixture.coordinator.signalWork();
            assertThat(fixture.tasks).hasSize(stopped);

            fixture.coordinator.start();
            int restarted = fixture.tasks.size();
            assertThat(restarted).isEqualTo(stopped + 4);
            fixture.tasks.get(stopped).work().run();
            fixture.coordinator.signalWork();
            fixture.last().work().run();

            verify(fixture.turns, times(3)).runOnce(any(Runnable.class));
            assertThat(fixture.coordinator.workerHealthSnapshot().operations().get("turn")).containsEntry("inFlight", 0);
        }
    }

    @Test
    void aRejectedHintDoesNotEscapeOrCreateARetrySubmissionLoop() {
        try (Fixture fixture = new Fixture(1)) {
            fixture.tasks.get(0).work().run();
            fixture.reject.set(true);
            int before = fixture.tasks.size();

            assertThatCode(() -> {
                for (int i = 0; i < 1_000; i++) {
                    fixture.coordinator.signalWork();
                }
            }).doesNotThrowAnyException();

            assertThat(fixture.tasks).hasSize(before);
            assertThat(fixture.rejections).isEqualTo(1);
        }
    }

    @Test
    void localHintAcquiresNewWorkWithoutWaitingForTheLongIdlePoll() throws Exception {
        DurableTurnWorker turns = mock(DurableTurnWorker.class);
        AtomicBoolean available = new AtomicBoolean();
        CountDownLatch idle = new CountDownLatch(1);
        CountDownLatch acquired = new CountDownLatch(1);
        when(turns.runOnce(any(Runnable.class))).thenAnswer(invocation -> {
            if (!available.getAndSet(false)) {
                idle.countDown();
                return false;
            }
            invocation.<Runnable>getArgument(0).run();
            acquired.countDown();
            return true;
        });
        DurableWorkerCoordinator coordinator = coordinator(turns, 1);
        coordinator.start();
        try {
            assertThat(idle.await(2, TimeUnit.SECONDS)).isTrue();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (!coordinator.workerHealthSnapshot().operations().get("turn").get("inFlight").equals(0)
                    && System.nanoTime() < deadline) {
                TimeUnit.MILLISECONDS.sleep(1);
            }
            assertThat(coordinator.workerHealthSnapshot().operations().get("turn")).containsEntry("inFlight", 0);

            available.set(true);
            coordinator.signalWork();
            // Without a hint this configuration waits at least 30 seconds before its next probe.
            assertThat(acquired.await(2, TimeUnit.SECONDS)).isTrue();
        } finally {
            coordinator.stop();
        }
    }

    private static DurableWorkerCoordinator coordinator(DurableTurnWorker turns, int capacity) {
        return new DurableWorkerCoordinator(mock(DurableStore.class), turns, mock(DurableEffectWorker.class),
                Optional.empty(), Optional.empty(), Duration.ofSeconds(60), Duration.ofHours(1), Duration.ofHours(1), 10,
                capacity, 1, 1, 1, new DurableRuntimeMetrics(), Duration.ofSeconds(2));
    }

    private record ScheduledTask(Runnable work, long delayNanos, ScheduledFuture<?> future) {}

    private static final class Fixture implements AutoCloseable {
        private final List<ScheduledTask> tasks = new ArrayList<>();
        private final AtomicBoolean reject = new AtomicBoolean();
        private int rejections;
        private final DurableTurnWorker turns = mock(DurableTurnWorker.class);
        private final MockedConstruction<ScheduledThreadPoolExecutor> construction;
        private final DurableWorkerCoordinator coordinator;

        private Fixture(int capacity) {
            construction = mockConstruction(ScheduledThreadPoolExecutor.class, (executor, context) -> {
                when(executor.schedule(any(Runnable.class), anyLong(), any(TimeUnit.class))).thenAnswer(invocation -> {
                    if (reject.get()) {
                        rejections++;
                        throw new RejectedExecutionException("stopped generation");
                    }
                    long nanos = invocation.<TimeUnit>getArgument(2).toNanos(invocation.getArgument(1));
                    ScheduledFuture<?> future = mock(ScheduledFuture.class);
                    when(future.getDelay(TimeUnit.NANOSECONDS)).thenReturn(nanos);
                    tasks.add(new ScheduledTask(invocation.getArgument(0), nanos, future));
                    return future;
                });
                when(executor.isTerminated()).thenReturn(true);
            });
            coordinator = coordinator(turns, capacity);
            coordinator.start();
        }

        private ScheduledTask last() {
            return tasks.get(tasks.size() - 1);
        }

        @Override
        public void close() {
            coordinator.stop();
            construction.close();
        }
    }
}
