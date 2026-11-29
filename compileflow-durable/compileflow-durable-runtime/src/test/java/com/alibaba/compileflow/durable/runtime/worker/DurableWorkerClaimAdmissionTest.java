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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.runtime.observability.DurableRuntimeMetrics;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.engine.ProcessRef;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class DurableWorkerClaimAdmissionTest {
    @ParameterizedTest
    @ValueSource(ints = {2, 4})
    void slowFirstDeliveryFillsOnlyReservedSlotsAndStopDrainsTrackedLeases(int capacity) throws Exception {
        DurableStore store = mock(DurableStore.class);
        ConcurrentLinkedQueue<DurableStore.OutboxClaim> queue = new ConcurrentLinkedQueue<>();
        for (int i = 0; i < capacity + 2; i++) {
            queue.add(claim());
        }
        AtomicInteger claimed = new AtomicInteger();
        AtomicInteger completed = new AtomicInteger();
        CountDownLatch entered = new CountDownLatch(capacity);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch renewed = new CountDownLatch(1);
        when(store.claimOutbox(any())).thenAnswer(ignored -> {
            var claim = queue.poll();
            if (claim != null) {
                claimed.incrementAndGet();
            }
            return Optional.ofNullable(claim);
        });
        when(store.renewOutboxLeases(any(), any())).thenAnswer(invocation -> {
            renewed.countDown();
            return invocation.getArgument(0);
        });
        when(store.completeOutbox(any())).thenAnswer(ignored -> {
            completed.incrementAndGet();
            return true;
        });
        DurableRuntimeMetrics metrics = new DurableRuntimeMetrics();
        try (DurableLeaseRenewer leases = new DurableLeaseRenewer(store, Duration.ofMillis(90), metrics)) {
            DurableOutboxPublisher outbox = new DurableOutboxPublisher(store,
                    event -> {
                        entered.countDown();
                        if (!release.await(3, TimeUnit.SECONDS)) {
                            throw new IllegalStateException("test delivery deadline exceeded");
                        }
                    }, new DurableOutboxPublisherOptions("claim-test", Duration.ofMillis(10), Duration.ofMillis(20), 3),
                    leases, metrics);
            DurableWorkerCoordinator coordinator = new DurableWorkerCoordinator(store, mock(DurableTurnWorker.class),
                    mock(DurableEffectWorker.class), Optional.of(outbox), Optional.empty(), Duration.ofMillis(5),
                    Duration.ofHours(1), Duration.ofHours(1), 10, 1, 1, 1, capacity, metrics, Duration.ofSeconds(2));
            coordinator.start();
            try {
                assertThat(entered.await(2, TimeUnit.SECONDS)).isTrue();
                assertThat(renewed.await(2, TimeUnit.SECONDS)).isTrue();
                assertThat(claimed).hasValue(capacity);
                assertThat(completed).hasValue(0);
                assertThat(leases.renewalHealth().outbox().activeAuthorities()).isEqualTo(capacity);
                var stopped = coordinator.stopAsync().toCompletableFuture();
                assertThat(stopped.isDone()).isFalse();
                release.countDown();
                stopped.get(2, TimeUnit.SECONDS);
                assertThat(completed).hasValue(capacity);
                assertThat(claimed).hasValue(capacity);
                assertThat(queue).hasSize(2);
                assertThat(leases.renewalHealth().outbox().activeAuthorities()).isZero();
            } finally {
                release.countDown();
                coordinator.stop();
            }
        }
    }

    private static DurableStore.OutboxClaim claim() {
        ProcessRunId run = new ProcessRunId(UUID.randomUUID().toString());
        var version = ProcessRef.version("test", "claim-admission", "v1");
        return new DurableStore.OutboxClaim(new DurableStore.OutboxLease(run, UUID.randomUUID(), UUID.randomUUID()), run,
                new DurableStore.RunProcess(UUID.randomUUID(), version.namespace(), version.code(), version),
                "RUN_SUCCEEDED", null, new DurableStore.Envelope("{}".getBytes(StandardCharsets.UTF_8)), 1,
                Instant.now().plusSeconds(30));
    }
}
