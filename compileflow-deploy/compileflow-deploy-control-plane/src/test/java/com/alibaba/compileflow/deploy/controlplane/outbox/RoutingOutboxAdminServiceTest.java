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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.alibaba.compileflow.deploy.spi.store.RoutingOutboxRecord;
import com.alibaba.compileflow.deploy.spi.store.RoutingOutboxStore;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

class RoutingOutboxAdminServiceTest {
    @Test
    void expiredClaimsDegradePipelineHealth() {
        RoutingOutboxStore outboxRepository = mock(RoutingOutboxStore.class);
        when(outboxRepository.countExpiredClaims()).thenReturn(1L);
        RoutingOutboxScheduler scheduler = mock(RoutingOutboxScheduler.class);
        when(scheduler.isRunning()).thenReturn(true);
        RoutingOutboxAdminService control = new RoutingOutboxAdminService(outboxRepository, scheduler);

        RoutingOutboxAdminService.PipelineHealth health = control.getHealth();

        assertThat(health.getProcessingCount()).isZero();
        assertThat(health.getExpiredClaimCount()).isOne();
        assertThat(health.getStatus()).isEqualTo("DEGRADED");
    }

    @Test
    void outboxRepositoryFailureMakesPipelineHealthDownWithoutLoggingSensitiveDetails() {
        String sensitive = "SQL payload=private-value credential=secret";
        IllegalStateException failure = new IllegalStateException(sensitive, new IllegalArgumentException(sensitive));
        failure.addSuppressed(new IllegalStateException(sensitive));
        RoutingOutboxStore outboxRepository = mock(RoutingOutboxStore.class);
        when(outboxRepository.countByStatus(RoutingOutboxRecord.Status.PENDING)).thenThrow(failure);
        RoutingOutboxScheduler scheduler = mock(RoutingOutboxScheduler.class);
        when(scheduler.isRunning()).thenReturn(true);
        RoutingOutboxAdminService control = new RoutingOutboxAdminService(outboxRepository, scheduler);
        Logger logger = (Logger) LoggerFactory.getLogger(RoutingOutboxAdminService.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            RoutingOutboxAdminService.PipelineHealth health = control.getHealth();
            assertThat(health.isOutboxStateAvailable()).isFalse();
            assertThat(health.getStatus()).isEqualTo("DOWN");
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
        assertThat(appender.list)
            .singleElement()
            .satisfies(event -> {
                assertThat(event.getThrowableProxy()).isNull();
                assertThat(event.getFormattedMessage())
                    .contains("Failed to query outbox health counts", IllegalStateException.class.getName())
                    .doesNotContain(sensitive);
            });
    }

    @Test
    void deadLetterRequeuePreservesRepositoryFailure() {
        RoutingOutboxStore outboxRepository = mock(RoutingOutboxStore.class);
        IllegalStateException failure = new IllegalStateException("repository unavailable");
        when(outboxRepository.requeueFailed()).thenThrow(failure);
        RoutingOutboxAdminService control =
                new RoutingOutboxAdminService(outboxRepository, mock(RoutingOutboxScheduler.class));

        assertThatThrownBy(control::requeueDeadLetters).isSameAs(failure);
    }

    @Test
    void pendingDeliveryWorkDoesNotMakeAHealthyAsyncPipelineDegraded() {
        RoutingOutboxStore outboxRepository = mock(RoutingOutboxStore.class);
        when(outboxRepository.countByStatus(RoutingOutboxRecord.Status.PENDING)).thenReturn(10_000L);
        RoutingOutboxScheduler scheduler = mock(RoutingOutboxScheduler.class);
        when(scheduler.isRunning()).thenReturn(true);
        RoutingOutboxAdminService control = new RoutingOutboxAdminService(outboxRepository, scheduler);

        RoutingOutboxAdminService.PipelineHealth health = control.getHealth();

        assertThat(health.getPendingCount()).isEqualTo(10_000L);
        assertThat(health.getStatus()).isEqualTo("UP");
    }

    @Test
    void stoppedSchedulerMakesPipelineHealthDown() {
        RoutingOutboxStore outboxRepository = mock(RoutingOutboxStore.class);
        RoutingOutboxAdminService control =
                new RoutingOutboxAdminService(outboxRepository, mock(RoutingOutboxScheduler.class));

        assertThat(control.getHealth().getStatus()).isEqualTo("DOWN");
    }
}
