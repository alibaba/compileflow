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
package com.alibaba.compileflow.deploy.controlplane.projection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

class DeploymentProjectionReconcilerLifecycleTest {
    @Test
    void scheduledFailuresDoNotLogExternalMessagesOrThrowableChains() throws Exception {
        String sensitive = "jdbc:postgresql://secret:password@host/private?token=secret-source";
        DeploymentProjectionReconciler task = mock(DeploymentProjectionReconciler.class);
        when(task.reconcile()).thenThrow(new IllegalStateException(sensitive, new IllegalArgumentException(sensitive)));
        CountDownLatch logged = new CountDownLatch(1);
        Logger logger = (Logger) LoggerFactory.getLogger(DeploymentProjectionReconciler.ScheduledReconciler.class);
        boolean additive = logger.isAdditive();
        ListAppender<ILoggingEvent> events = new ListAppender<>() {
            @Override
            protected void append(ILoggingEvent event) {
                super.append(event);
                logged.countDown();
            }
        };
        events.start();
        logger.addAppender(events);
        logger.setAdditive(false);
        try (DeploymentProjectionReconciler.ScheduledReconciler scheduled =
                new DeploymentProjectionReconciler.ScheduledReconciler(task, Duration.ofDays(1))) {
            scheduled.start();
            assertThat(logged.await(2, TimeUnit.SECONDS)).isTrue();
            assertThat(events.list)
                .singleElement()
                .satisfies(event -> {
                    assertThat(event.getThrowableProxy()).isNull();
                    assertThat(event.getFormattedMessage())
                        .contains("failureType=" + IllegalStateException.class.getName())
                        .doesNotContain(sensitive);
                });
        } finally {
            logger.detachAppender(events);
            logger.setAdditive(additive);
            events.stop();
        }
    }

    @Test
    void activeTaskCannotCloseItsOwnScheduler() throws Exception {
        DeploymentProjectionReconciler task = mock(DeploymentProjectionReconciler.class);
        AtomicReference<DeploymentProjectionReconciler.ScheduledReconciler> owner = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        CountDownLatch checked = new CountDownLatch(1);
        when(task.reconcile()).thenAnswer(invocation -> {
            try {
                assertThatIllegalStateException().isThrownBy(owner.get()::close).withMessageContaining("active task");
            } catch (Throwable assertion) {
                failure.set(assertion);
            } finally {
                checked.countDown();
            }
            return null;
        });
        try (DeploymentProjectionReconciler.ScheduledReconciler scheduled =
                new DeploymentProjectionReconciler.ScheduledReconciler(task, Duration.ofDays(1))) {
            owner.set(scheduled);
            scheduled.start();
            assertThat(checked.await(2, TimeUnit.SECONDS)).isTrue();
            assertThat(failure).hasNullValue();
            scheduled.start();
        }
    }

    @Test
    void interruptedCloseWaitsForCleanupWithoutHoldingTheSchedulerMonitor() throws Exception {
        DeploymentProjectionReconciler task = mock(DeploymentProjectionReconciler.class);
        AtomicReference<DeploymentProjectionReconciler.ScheduledReconciler> owner = new AtomicReference<>();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch completed = new CountDownLatch(1);
        CountDownLatch closed = new CountDownLatch(1);
        when(task.reconcile()).thenAnswer(invocation -> {
            started.countDown();
            try {
                new CountDownLatch(1).await();
            } catch (InterruptedException stop) {
                interrupted.countDown();
                owner.get().stop();
                assertThat(release.await(5, TimeUnit.SECONDS)).isTrue();
            } finally {
                completed.countDown();
            }
            return null;
        });

        DeploymentProjectionReconciler.ScheduledReconciler reconciler =
                new DeploymentProjectionReconciler.ScheduledReconciler(task, Duration.ofDays(1));
        owner.set(reconciler);
        AtomicBoolean closeReturnedInterrupted = new AtomicBoolean();
        Thread closer = new Thread(() -> {
            Thread.currentThread().interrupt();
            try {
                reconciler.close();
                closeReturnedInterrupted.set(Thread.currentThread().isInterrupted());
            } finally {
                closed.countDown();
            }
        });
        try {
            reconciler.start();
            assertThat(started.await(1, TimeUnit.SECONDS)).isTrue();
            closer.start();

            assertThat(interrupted.await(1, TimeUnit.SECONDS)).isTrue();
            assertThat(closed.await(1500, TimeUnit.MILLISECONDS)).isFalse();
            assertThat(completed.getCount()).isOne();
            release.countDown();
            assertThat(closed.await(2, TimeUnit.SECONDS)).isTrue();
            assertThat(completed.getCount()).isZero();
            assertThat(closeReturnedInterrupted).isTrue();
        } finally {
            release.countDown();
            closer.join(2000);
            reconciler.close();
        }
    }
}
