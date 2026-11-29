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
package com.alibaba.compileflow.deploy.controlplane.outbox;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.turbo.TurboFilter;
import ch.qos.logback.core.spi.FilterReply;
import org.slf4j.Marker;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;
import static org.mockito.Mockito.anyInt;
import static org.mockito.Mockito.anyLong;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.alibaba.compileflow.deploy.spi.store.RoutingOutboxStore;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;

class RoutingOutboxSchedulerTest {
    private static RoutingOutboxDispatcher idleDispatcher() {
        RoutingOutboxDispatcher dispatcher = mock(RoutingOutboxDispatcher.class);
        when(dispatcher.awaitIdle(anyLong())).thenReturn(true);
        when(dispatcher.dispatch()).thenReturn(new RoutingOutboxDispatcher.DispatchResult(0, 0, false));
        return dispatcher;
    }

    @Test
    void dispatchWorkerDoesNotInheritStartupContext() throws Exception {
        InheritableThreadLocal<String> ambient = new InheritableThreadLocal<>();
        ambient.set("startup-context");
        RoutingOutboxDispatcher dispatcher = idleDispatcher();
        AtomicReference<String> observed = new AtomicReference<>("not-run");
        CountDownLatch dispatched = new CountDownLatch(1);
        when(dispatcher.dispatch()).thenAnswer(invocation -> {
            observed.set(ambient.get());
            dispatched.countDown();
            return new RoutingOutboxDispatcher.DispatchResult(0, 0, false);
        });

        try (RoutingOutboxScheduler scheduler = new RoutingOutboxScheduler(dispatcher, Duration.ofMillis(5))) {
            scheduler.start();
            assertThat(dispatched.await(2, TimeUnit.SECONDS)).isTrue();
            assertThat(observed.get()).isNull();
            assertThat(ambient.get()).isEqualTo("startup-context");
        } finally {
            ambient.remove();
        }
    }

    @Test
    void constructorRejectsNonPositiveIntervals() {
        RoutingOutboxDispatcher dispatcher = mock(RoutingOutboxDispatcher.class);

        assertThatIllegalArgumentException().isThrownBy(() -> new RoutingOutboxScheduler(dispatcher, Duration.ZERO));
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new RoutingOutboxScheduler(dispatcher, Duration.ofMillis(1), null, null, Duration.ZERO));
        assertThatNullPointerException()
            .isThrownBy(() -> new RoutingOutboxScheduler(dispatcher, Duration.ofMillis(1), null, Duration.ofMillis(1)));
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new RoutingOutboxScheduler(dispatcher, Duration.ofMillis(1),
                    mock(RoutingOutboxStore.class), Duration.ZERO));
    }

    @Test
    void retentionCleanupRunsFromImmutableConstructionPolicy() {
        RoutingOutboxDispatcher dispatcher = idleDispatcher();
        RoutingOutboxStore repository = mock(RoutingOutboxStore.class);
        try (RoutingOutboxScheduler scheduler = new RoutingOutboxScheduler(dispatcher, Duration.ofMillis(5), repository,
                Duration.ofSeconds(1), Duration.ofMillis(5))) {
            scheduler.start();

            verify(repository, timeout(1_000).atLeastOnce()).deleteDeliveredOlderThan(1_000L, 1_000);
        }
    }

    @Test
    void saturatedRetentionCleanupContinuesWithoutWaitingForThePeriodicCadence() throws Exception {
        RoutingOutboxDispatcher dispatcher = idleDispatcher();
        RoutingOutboxStore repository = mock(RoutingOutboxStore.class);
        AtomicInteger calls = new AtomicInteger();
        CountDownLatch completed = new CountDownLatch(2);
        long[] callNanos = new long[2];
        when(repository.deleteDeliveredOlderThan(1_000L, 1_000)).thenAnswer(invocation -> {
            int call = calls.getAndIncrement();
            if (call < callNanos.length) {
                callNanos[call] = System.nanoTime();
                completed.countDown();
            }
            return call == 0 ? 1_000 : 0;
        });
        try (RoutingOutboxScheduler scheduler = new RoutingOutboxScheduler(dispatcher, Duration.ofHours(1), repository,
                Duration.ofSeconds(1), Duration.ofSeconds(1))) {
            scheduler.start();

            assertThat(completed.await(2, TimeUnit.SECONDS)).isTrue();
            assertThat(Duration.ofNanos(callNanos[1] - callNanos[0])).isLessThan(Duration.ofMillis(500));
        }
    }

    @Test
    void dispatchRunsOnItsOwnCadenceWithoutRetention() {
        RoutingOutboxDispatcher dispatcher = idleDispatcher();
        try (RoutingOutboxScheduler scheduler = new RoutingOutboxScheduler(dispatcher, Duration.ofMillis(5))) {
            scheduler.start();

            verify(dispatcher, timeout(1_000).atLeastOnce()).dispatch();
        }
    }

    @Test
    void commitSignalRequestsDispatchWithoutWaitingForThePeriodicCadence() throws Exception {
        RoutingOutboxDispatcher dispatcher = idleDispatcher();
        CountDownLatch requestedDispatch = new CountDownLatch(1);
        when(dispatcher.dispatch()).thenAnswer(invocation -> {
            requestedDispatch.countDown();
            return new RoutingOutboxDispatcher.DispatchResult(0, 0, false);
        });

        try (RoutingOutboxScheduler scheduler = new RoutingOutboxScheduler(dispatcher, Duration.ofHours(1))) {
            scheduler.start();
            scheduler.requestDispatch();

            assertThat(requestedDispatch.await(1, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void commitSignalDuringRequestedDispatchRunsAnotherCycle() throws Exception {
        RoutingOutboxDispatcher dispatcher = idleDispatcher();
        CountDownLatch requestedDispatchStarted = new CountDownLatch(1);
        CountDownLatch releaseRequestedDispatch = new CountDownLatch(1);
        CountDownLatch followUpDispatch = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        when(dispatcher.dispatch()).thenAnswer(invocation -> {
            int call = calls.incrementAndGet();
            if (call == 1) {
                requestedDispatchStarted.countDown();
                assertThat(releaseRequestedDispatch.await(1, TimeUnit.SECONDS)).isTrue();
            } else if (call == 2) {
                followUpDispatch.countDown();
            }
            return new RoutingOutboxDispatcher.DispatchResult(0, 0, false);
        });

        try (RoutingOutboxScheduler scheduler = new RoutingOutboxScheduler(dispatcher, Duration.ofHours(1))) {
            scheduler.start();
            scheduler.requestDispatch();
            assertThat(requestedDispatchStarted.await(1, TimeUnit.SECONDS)).isTrue();
            scheduler.requestDispatch();
            releaseRequestedDispatch.countDown();

            assertThat(followUpDispatch.await(1, TimeUnit.SECONDS)).isTrue();
            TimeUnit.MILLISECONDS.sleep(50);
            assertThat(calls).hasValue(2);
        } finally {
            releaseRequestedDispatch.countDown();
        }
    }

    @Test
    void saturatedDispatchContinuesWithoutWaitingForThePeriodicCadence() throws Exception {
        RoutingOutboxDispatcher dispatcher = idleDispatcher();
        CountDownLatch followUpDispatch = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        when(dispatcher.dispatch()).thenAnswer(invocation -> {
            if (calls.incrementAndGet() == 1) {
                return new RoutingOutboxDispatcher.DispatchResult(50, 50, true);
            }
            followUpDispatch.countDown();
            return new RoutingOutboxDispatcher.DispatchResult(0, 0, false);
        });

        try (RoutingOutboxScheduler scheduler = new RoutingOutboxScheduler(dispatcher, Duration.ofHours(1))) {
            scheduler.start();
            scheduler.requestDispatch();

            assertThat(followUpDispatch.await(1, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void stopCanBeFollowedByStartWithoutTerminatingTheDispatcher() throws Exception {
        RoutingOutboxDispatcher dispatcher = idleDispatcher();
        AtomicInteger phase = new AtomicInteger(1);
        CountDownLatch firstDispatch = new CountDownLatch(1);
        CountDownLatch resumedDispatch = new CountDownLatch(1);
        when(dispatcher.dispatch()).thenAnswer(invocation -> {
            if (phase.get() == 1) {
                firstDispatch.countDown();
            } else {
                resumedDispatch.countDown();
            }
            return new RoutingOutboxDispatcher.DispatchResult(0, 0, false);
        });

        try (RoutingOutboxScheduler scheduler = new RoutingOutboxScheduler(dispatcher, Duration.ofMillis(5))) {
            scheduler.start();
            assertThat(firstDispatch.await(1, TimeUnit.SECONDS)).isTrue();
            scheduler.stop();

            phase.set(2);
            scheduler.start();
            assertThat(resumedDispatch.await(1, TimeUnit.SECONDS)).isTrue();
        }

        verify(dispatcher).stop();
    }

    @Test
    void stopWaitsForAnActiveDispatchCycle() throws Exception {
        RoutingOutboxDispatcher dispatcher = idleDispatcher();
        CountDownLatch dispatchStarted = new CountDownLatch(1);
        CountDownLatch releaseDispatch = new CountDownLatch(1);
        CountDownLatch stopped = new CountDownLatch(1);
        when(dispatcher.dispatch()).thenAnswer(invocation -> {
            dispatchStarted.countDown();
            assertThat(releaseDispatch.await(1, TimeUnit.SECONDS)).isTrue();
            return new RoutingOutboxDispatcher.DispatchResult(0, 0, false);
        });

        try (RoutingOutboxScheduler scheduler = new RoutingOutboxScheduler(dispatcher, Duration.ofHours(1))) {
            scheduler.start();
            scheduler.requestDispatch();
            assertThat(dispatchStarted.await(1, TimeUnit.SECONDS)).isTrue();

            Thread stopper = new Thread(() -> {
                scheduler.stop();
                stopped.countDown();
            });
            stopper.start();
            assertThat(stopped.await(100, TimeUnit.MILLISECONDS)).isFalse();

            releaseDispatch.countDown();
            assertThat(stopped.await(1, TimeUnit.SECONDS)).isTrue();
            stopper.join();
        } finally {
            releaseDispatch.countDown();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void failedCyclesRetryWithoutLoggingSensitiveDetails(boolean cleanup) throws Exception {
        String sensitive = "SQL payload=private-value credential=secret";
        IllegalStateException failure = new IllegalStateException(sensitive, new IllegalArgumentException(sensitive));
        failure.addSuppressed(new IllegalStateException(sensitive));
        RoutingOutboxDispatcher dispatcher = idleDispatcher();
        RoutingOutboxStore repository = mock(RoutingOutboxStore.class);
        CountDownLatch recovered = new CountDownLatch(1);
        AtomicInteger cycles = new AtomicInteger();
        if (cleanup) {
            when(repository.deleteDeliveredOlderThan(1_000L, 1_000)).thenAnswer(invocation -> {
                if (cycles.incrementAndGet() == 1) {
                    throw failure;
                }
                recovered.countDown();
                return 0;
            });
        } else {
            when(dispatcher.dispatch()).thenAnswer(invocation -> {
                if (cycles.incrementAndGet() == 1) {
                    throw failure;
                }
                recovered.countDown();
                return new RoutingOutboxDispatcher.DispatchResult(0, 0, false);
            });
        }
        Logger logger = (Logger) LoggerFactory.getLogger(RoutingOutboxScheduler.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try (RoutingOutboxScheduler scheduler = new RoutingOutboxScheduler(dispatcher, Duration.ofMillis(1), repository,
                Duration.ofSeconds(1), Duration.ofMillis(1))) {
            scheduler.start();
            assertThat(recovered.await(3, TimeUnit.SECONDS)).isTrue();
            assertThat(scheduler.isRunning()).isTrue();
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
        String message = cleanup ? "Outbox retention cleanup failed" : "Unhandled error in outbox dispatch cycle";
        assertThat(appender.list)
            .filteredOn(event -> event.getFormattedMessage().contains(message))
            .singleElement()
            .satisfies(event -> {
                assertThat(event.getThrowableProxy()).isNull();
                assertThat(event.getFormattedMessage()).contains(IllegalStateException.class.getName()).doesNotContain(
                        sensitive);
            });
    }

    @Test
    void activeScheduledTaskCannotCloseItsOwnScheduler() throws Exception {
        RoutingOutboxDispatcher dispatcher = idleDispatcher();
        AtomicReference<RoutingOutboxScheduler> owner = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        CountDownLatch checked = new CountDownLatch(1);
        when(dispatcher.dispatch()).thenAnswer(invocation -> {
            try {
                assertThatIllegalStateException().isThrownBy(owner.get()::close).withMessageContaining("active task");
                assertThat(owner.get().isRunning()).isTrue();
            } catch (Throwable assertion) {
                failure.set(assertion);
            } finally {
                checked.countDown();
            }
            return new RoutingOutboxDispatcher.DispatchResult(0, 0, false);
        });
        try (RoutingOutboxScheduler scheduler = new RoutingOutboxScheduler(dispatcher, Duration.ofDays(1))) {
            owner.set(scheduler);
            scheduler.start();
            scheduler.requestDispatch();
            assertThat(checked.await(2, TimeUnit.SECONDS)).isTrue();
            assertThat(failure).hasNullValue();
            assertThat(scheduler.isRunning()).isTrue();
        }
    }

    @Test
    void directDispatchCallbackCannotCloseTheSchedulerOrStopFutureDispatch() {
        RoutingOutboxStore repository = mock(RoutingOutboxStore.class);
        RoutingOutboxDispatcher dispatcher = new RoutingOutboxDispatcher(repository,
                mock(RoutingStateDeliveryTarget.class),
                new RoutingOutboxDispatchPolicy(1, Duration.ofSeconds(30), 3, Duration.ofMillis(1),
                        Duration.ofSeconds(1)));
        try (RoutingOutboxScheduler scheduler = new RoutingOutboxScheduler(dispatcher, Duration.ofDays(1))) {
            when(repository.claimPending(anyInt(), anyString(), anyLong())).thenAnswer(invocation -> {
                assertThatIllegalStateException().isThrownBy(scheduler::close).withMessageContaining("active task");
                return List.of();
            });
            assertThat(dispatcher.dispatch().claimed()).isZero();
            assertThat(dispatcher.dispatch().claimed()).isZero();
            verify(repository, times(2)).claimPending(anyInt(), anyString(), anyLong());
        }
    }

    @Test
    void interruptedCloseWaitsForAClaimMadeOutsideTheOwnedExecutor() throws Exception {
        RoutingOutboxStore repository = mock(RoutingOutboxStore.class);
        RoutingOutboxDispatcher dispatcher = new RoutingOutboxDispatcher(repository,
                mock(RoutingStateDeliveryTarget.class),
                new RoutingOutboxDispatchPolicy(1, Duration.ofSeconds(30), 3, Duration.ofMillis(1),
                        Duration.ofSeconds(1)));
        CountDownLatch claimed = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch closed = new CountDownLatch(1);
        AtomicBoolean restoredInterrupt = new AtomicBoolean();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        when(repository.claimPending(anyInt(), anyString(), anyLong())).thenAnswer(invocation -> {
            claimed.countDown();
            assertThat(release.await(5, TimeUnit.SECONDS)).isTrue();
            return List.of();
        });
        RoutingOutboxScheduler scheduler = new RoutingOutboxScheduler(dispatcher, Duration.ofDays(1));
        Thread caller = new Thread(() -> {
            try {
                dispatcher.dispatch();
            } catch (Throwable error) {
                failure.set(error);
            }
        });
        Thread closer = new Thread(() -> {
            Thread.currentThread().interrupt();
            try {
                scheduler.close();
                restoredInterrupt.set(Thread.currentThread().isInterrupted());
            } catch (Throwable error) {
                failure.compareAndSet(null, error);
            } finally {
                closed.countDown();
            }
        });
        try {
            caller.start();
            assertThat(claimed.await(2, TimeUnit.SECONDS)).isTrue();
            closer.start();
            assertThat(closed.await(100, TimeUnit.MILLISECONDS)).isFalse();
            release.countDown();
            assertThat(closed.await(2, TimeUnit.SECONDS)).isTrue();
            assertThat(restoredInterrupt).isTrue();
        } finally {
            release.countDown();
            caller.join(2000);
            closer.join(2000);
            scheduler.close();
        }
        assertThat(failure).hasNullValue();
    }

    @Test
    void loggingFailureDoesNotChangeSchedulerLifecycle() {
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        AtomicInteger failures = new AtomicInteger();
        TurboFilter filter = new TurboFilter() {
            @Override
            public FilterReply decide(Marker marker, Logger logger, Level level, String format, Object[] arguments,
                    Throwable failure) {
                if (logger.getName().equals(RoutingOutboxScheduler.class.getName())) {
                    failures.incrementAndGet();
                    throw new IllegalStateException("logging unavailable");
                }
                return FilterReply.NEUTRAL;
            }
        };
        filter.start();
        context.addTurboFilter(filter);
        RoutingOutboxDispatcher dispatcher = idleDispatcher();
        try (RoutingOutboxScheduler scheduler = new RoutingOutboxScheduler(dispatcher, Duration.ofHours(1))) {
            scheduler.start();
            assertThat(scheduler.isRunning()).isTrue();
            scheduler.stop();
            assertThat(scheduler.isRunning()).isFalse();
        } finally {
            context.getTurboFilterList().remove(filter);
            filter.stop();
        }
        assertThat(failures.get()).isGreaterThanOrEqualTo(3);
        verify(dispatcher).stop();
    }

    @Test
    void closedSchedulerCannotBeRestarted() {
        RoutingOutboxScheduler scheduler = new RoutingOutboxScheduler(idleDispatcher(), Duration.ofMillis(5));
        scheduler.close();

        assertThatIllegalStateException().isThrownBy(scheduler::start).withMessage("RoutingOutboxScheduler is closed");
    }
}
