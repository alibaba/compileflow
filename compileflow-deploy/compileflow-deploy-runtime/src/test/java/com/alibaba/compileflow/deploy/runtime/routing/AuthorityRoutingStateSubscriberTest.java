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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.alibaba.compileflow.deploy.api.error.DeploymentErrorCode;
import com.alibaba.compileflow.deploy.runtime.observability.DeploymentRuntimeMetrics;
import com.alibaba.compileflow.deploy.runtime.observability.DeploymentRuntimeMetrics.AttemptOutcome;
import com.alibaba.compileflow.deploy.spi.store.ProcessAliasRecord;
import com.alibaba.compileflow.deploy.spi.store.ProcessAliasStore;
import com.alibaba.compileflow.engine.ProcessRef;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.turbo.TurboFilter;
import ch.qos.logback.core.spi.FilterReply;
import org.slf4j.LoggerFactory;
import org.slf4j.Marker;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;

class AuthorityRoutingStateSubscriberTest {
    private static final Duration INTERVAL = Duration.ofMillis(25);

    @Test
    void diagnosticFailureDoesNotStopPollingOrInheritCallerContext() {
        ProcessRef.Alias ref = alias("isolated");
        ProcessAliasStore source = mock(ProcessAliasStore.class);
        DeploymentRuntimeMetrics metrics = new DeploymentRuntimeMetrics();
        InheritableThreadLocal<String> ambient = new InheritableThreadLocal<>();
        ambient.set("request-context");
        AtomicReference<String> captured = new AtomicReference<>("not-read");
        AtomicInteger attempts = new AtomicInteger();
        when(source.findAliases(anyList())).thenAnswer(ignored -> {
            captured.set(ambient.get());
            if (attempts.incrementAndGet() == 1) {
                throw new IllegalStateException("unavailable");
            }
            return List.of(record(ref, 1));
        });
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        AtomicInteger logFailures = new AtomicInteger();
        TurboFilter filter = new TurboFilter() {
            @Override
            public FilterReply decide(Marker marker, Logger logger, Level level, String format, Object[] arguments,
                    Throwable failure) {
                if (logger.getName().equals(AuthorityRoutingStateSubscriber.class.getName())) {
                    logFailures.incrementAndGet();
                    throw new IllegalStateException("logging unavailable");
                }
                return FilterReply.NEUTRAL;
            }
        };
        filter.start();
        context.addTurboFilter(filter);
        try (var subscriber = new AuthorityRoutingStateSubscriber(source, List.of(ref), INTERVAL, metrics)) {
            AtomicInteger delivered = new AtomicInteger();
            subscriber.start(update -> delivered.incrementAndGet());
            Awaitility
                .await()
                .atMost(Duration.ofSeconds(5))
                .until(() -> metrics.authorityPollCount(AttemptOutcome.FAILURE) > 0
                        && metrics.authorityPollCount(AttemptOutcome.SUCCESS) > 0 && delivered.get() > 0);
            assertThat(logFailures.get()).isPositive();
            assertThat(captured.get()).isNull();
            assertThat(ambient.get()).isEqualTo("request-context");
        } finally {
            ambient.remove();
            context.getTurboFilterList().remove(filter);
            filter.stop();
        }
    }

    @Test
    void boundsExactBatchesAndContinuesAfterOneBatchFails() {
        List<ProcessRef.Alias> aliases = IntStream
            .range(0, 401)
            .mapToObj(index -> alias("flow" + index))
            .toList();
        ProcessAliasStore source = mock(ProcessAliasStore.class);
        DeploymentRuntimeMetrics metrics = new DeploymentRuntimeMetrics();
        AtomicBoolean failed = new AtomicBoolean(true);
        AtomicInteger maximumBatch = new AtomicInteger();
        when(source.findAliases(anyList())).thenAnswer(invocation -> {
            List<ProcessRef.Alias> requested = invocation.getArgument(0);
            maximumBatch.accumulateAndGet(requested.size(), Math::max);
            if (requested.contains(aliases.get(0)) && failed.get()) {
                throw new IllegalStateException("database unavailable for first batch");
            }
            return requested.stream().map(ref -> record(ref, 1)).toList();
        });
        Map<String, Long> revisions = new ConcurrentHashMap<>();
        try (var subscriber = new AuthorityRoutingStateSubscriber(source, aliases, INTERVAL, metrics)) {
            subscriber.start(update -> revisions.put(update.getCode(), update.getRevision()));
            Awaitility
                .await()
                .atMost(Duration.ofSeconds(5))
                .until(() -> revisions.size() == 201 && metrics.getErrorCount(DeploymentErrorCode.STORAGE_ERROR) > 0);
            assertThat(maximumBatch.get()).isEqualTo(200);
            assertThat(metrics.getLastSuccessfulAuthorityPollEpochMillis()).isZero();
            Awaitility
                .await()
                .atMost(Duration.ofSeconds(5))
                .until(() -> metrics.authorityPollCount(AttemptOutcome.FAILURE) > 0);
            failed.set(false);
            Awaitility
                .await()
                .atMost(Duration.ofSeconds(5))
                .until(() -> revisions.size() == 401 && metrics.authorityPollCount(AttemptOutcome.SUCCESS) > 0);
            assertThat(metrics.getLastSuccessfulAuthorityPollEpochMillis()).isPositive();
        }
    }

    @Test
    void missingObservedAliasDoesNotInventDeletionOrBlockAnotherRoute() {
        ProcessRef.Alias first = alias("first");
        ProcessRef.Alias second = alias("second");
        ProcessAliasStore source = mock(ProcessAliasStore.class);
        DeploymentRuntimeMetrics metrics = new DeploymentRuntimeMetrics();
        AtomicReference<List<ProcessAliasRecord>> rows =
                new AtomicReference<>(List.of(record(first, 1), record(second, 1)));
        when(source.findAliases(anyList())).thenAnswer(ignored -> rows.get());
        Map<String, DesiredRoutingState> updates = new ConcurrentHashMap<>();
        try (var subscriber = new AuthorityRoutingStateSubscriber(source, List.of(first, second), INTERVAL, metrics)) {
            subscriber.start(update -> updates.put(update.getCode(), update));
            Awaitility
                .await()
                .atMost(Duration.ofSeconds(5))
                .until(() -> updates.size() == 2);
            rows.set(List.of(record(second, 2)));
            Awaitility
                .await()
                .atMost(Duration.ofSeconds(5))
                .until(() -> updates.get(second.code()).getRevision() == 2);
            assertThat(updates.get(first.code()).getRevision()).isEqualTo(1);
            assertThat(updates.get(first.code()).isDeleted()).isFalse();
            assertThat(metrics.getErrorCount(DeploymentErrorCode.STORAGE_ERROR)).isPositive();
        }
    }

    @Test
    void rejectsOversizedForeignAndDuplicateBatchesBeforeDeliveringAnyRoute() {
        ProcessRef.Alias expected = alias("expected");
        ProcessRef.Alias second = alias("second");
        List<List<ProcessAliasRecord>> invalidResponses = List.of(List.of(record(expected, 1), record(second, 1),
                        record(alias("extra"), 1)), List.of(record(expected, 1), record(alias("foreign"), 1)),
                List.of(record(expected, 1), record(expected, 1)));
        for (List<ProcessAliasRecord> invalid : invalidResponses) {
            ProcessAliasStore source = mock(ProcessAliasStore.class);
            DeploymentRuntimeMetrics metrics = new DeploymentRuntimeMetrics();
            AtomicReference<List<ProcessAliasRecord>> rows = new AtomicReference<>(invalid);
            when(source.findAliases(anyList())).thenAnswer(ignored -> rows.get());
            AtomicInteger delivered = new AtomicInteger();
            try (var subscriber =
                    new AuthorityRoutingStateSubscriber(source, List.of(expected, second), INTERVAL, metrics)) {
                subscriber.start(update -> delivered.incrementAndGet());
                Awaitility
                    .await()
                    .atMost(Duration.ofSeconds(5))
                    .until(() -> metrics.authorityPollCount(AttemptOutcome.FAILURE) > 0);
                assertThat(delivered.get()).isZero();
                assertThat(metrics.getLastSuccessfulAuthorityPollEpochMillis()).isZero();
                rows.set(List.of(record(expected, 1)));
                Awaitility
                    .await()
                    .atMost(Duration.ofSeconds(5))
                    .until(() -> metrics.authorityPollCount(AttemptOutcome.SUCCESS) > 0);
                assertThat(delivered.get()).isPositive();
            }
        }
    }

    @Test
    // Explicit close verifies the terminal lifecycle before the scope exits.
    @SuppressWarnings("try")
    void stopDrainsInFlightReadBeforeRestartAndCloseIsTerminal() throws Exception {
        ProcessRef.Alias ref = alias("flow");
        ProcessAliasStore source = mock(ProcessAliasStore.class);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(source.findAliases(anyList())).thenAnswer(ignored -> {
            entered.countDown();
            assertThat(release.await(5, TimeUnit.SECONDS)).isTrue();
            return List.of(record(ref, 1));
        });
        AtomicInteger delivered = new AtomicInteger();
        var subscriber =
                new AuthorityRoutingStateSubscriber(source, List.of(ref), INTERVAL, new DeploymentRuntimeMetrics());
        try (subscriber) {
            subscriber.start(update -> delivered.incrementAndGet());
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            Thread stopper = new Thread(subscriber::stop);
            stopper.start();
            try {
                Awaitility
                    .await()
                    .atMost(Duration.ofSeconds(2))
                    .until(() -> stopper.getState() == Thread.State.WAITING
                            || stopper.getState() == Thread.State.TIMED_WAITING);
                assertThat(stopper.isAlive()).isTrue();
            } finally {
                release.countDown();
                stopper.join(5000);
            }
            assertThat(stopper.isAlive()).isFalse();
            assertThat(delivered.get()).isZero();
            subscriber.start(update -> delivered.incrementAndGet());
            Awaitility
                .await()
                .atMost(Duration.ofSeconds(5))
                .until(() -> delivered.get() > 0);
            subscriber.stop();
        }
        assertThatThrownBy(() -> subscriber.start(update -> {})).isInstanceOf(IllegalStateException.class);
    }

    private static ProcessRef.Alias alias(String code) {
        return ProcessRef.alias("default", code, "production");
    }

    private static ProcessAliasRecord record(ProcessRef.Alias ref, long revision) {
        return ProcessAliasRecord
            .builder()
            .namespace(ref.namespace())
            .code(ref.code())
            .alias(ref.alias())
            .stableVersion("v" + revision)
            .revision(revision)
            .updatedBy("test")
            .updatedAt(revision)
            .build();
    }
}
