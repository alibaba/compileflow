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
package com.alibaba.compileflow.deploy.spring.boot.autoconfigure.routing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.alibaba.compileflow.deploy.controlplane.outbox.RoutingOutboxDispatchPolicy;
import com.alibaba.compileflow.deploy.controlplane.outbox.RoutingOutboxDispatcher;
import com.alibaba.compileflow.deploy.protocol.RoutingStateCodec;
import com.alibaba.compileflow.deploy.protocol.RoutingStateKeys;
import com.alibaba.compileflow.deploy.runtime.routing.DesiredRoutingState;
import com.alibaba.compileflow.deploy.runtime.routing.LocalRoutingConvergence;
import com.alibaba.compileflow.deploy.runtime.routing.LocalRoutingReconciler;
import com.alibaba.compileflow.deploy.spi.store.ProcessAliasRecord;
import com.alibaba.compileflow.deploy.spi.store.ProcessAliasStore;
import com.alibaba.compileflow.deploy.spi.store.RoutingOutboxRecord;
import com.alibaba.compileflow.deploy.spi.store.RoutingOutboxStore;
import com.alibaba.compileflow.engine.ProcessRef;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class EmbeddedOutboxAdmissionTest {
    private static final String FLOW = "checkout";
    private static final String ALIAS = "production";
    private static final String NAMESPACE = "default";

    @ParameterizedTest
    @ValueSource(strings = {FLOW, "another.flow"})
    void replayWaitsForAnInstallationAndReadsLatestAuthorityBeforeAcknowledging(String busyFlow) throws Exception {
        var aliases = mock(ProcessAliasStore.class);
        var store = mock(RoutingOutboxStore.class);
        var reconciler = mock(LocalRoutingReconciler.class);
        var busy = new CompletableFuture<Void>();
        var publishing = new CompletableFuture<Void>();
        var started = new CountDownLatch(1);
        var replayStarted = new CountDownLatch(1);
        var applied = new CountDownLatch(1);
        var workers = Executors.newFixedThreadPool(2);
        var currentRevision = new AtomicLong(4L);
        when(aliases.findAlias(anyString(), anyString(), anyString()))
            .thenAnswer(invocation -> Optional.of(record(invocation.getArgument(1), currentRevision.get())));
        when(reconciler.apply(any())).thenAnswer(invocation -> {
            DesiredRoutingState change = invocation.getArgument(0);
            if (started.getCount() > 0) {
                assertThat(change.getRevision()).isEqualTo(4L);
                assertThat(change.getCode()).isEqualTo(busyFlow);
                started.countDown();
                return busy;
            }
            assertThat(change.getRevision()).isEqualTo(5L);
            assertThat(change.getCode()).isEqualTo(FLOW);
            applied.countDown();
            return publishing;
        });
        String key = RoutingStateKeys.aliasState("test.", NAMESPACE, FLOW, ALIAS);
        String payload = RoutingStateCodec.aliasStateJson(NAMESPACE, FLOW, ALIAS, "v3", null, null, 3L, "actor", 1L);
        var row = new RoutingOutboxRecord(3L, NAMESPACE, FLOW, ALIAS, key, payload,
                RoutingOutboxRecord.Status.PROCESSING, 0, null, null, "lease", System.currentTimeMillis() + 60000, 1L,
                1L);
        when(store.claimPending(anyInt(), anyString(), anyLong())).thenReturn(List.of(row));
        when(store.markDelivered(3L, "lease")).thenReturn(1);
        when(store.markFailed(anyLong(), anyString(), anyString(), anyInt(), anyLong())).thenReturn(1);
        try (var convergence = new LocalRoutingConvergence(reconciler, 1)) {
            var converger = new EmbeddedAliasRouteConverger(aliases, convergence, Duration.ofSeconds(5));
            var target = new LocalReadyRoutingStateDeliveryTarget((alias, revision) -> {
                replayStarted.countDown();
                converger.convergeCommitted(alias, revision);
            });
            var policy =
                    new RoutingOutboxDispatchPolicy(1, Duration.ofMinutes(1), 10, Duration.ofMillis(100),
                            Duration.ofSeconds(1));
            var dispatcher = new RoutingOutboxDispatcher(store, target, policy);
            var foreground =
                    workers.submit(() -> converger.convergeCommitted(ProcessRef.alias(NAMESPACE, busyFlow, ALIAS), 4L));
            assertThat(started.await(2, TimeUnit.SECONDS)).isTrue();
            var replay = workers.submit(dispatcher::dispatch);
            assertThat(replayStarted.await(2, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> replay.get(100, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            // The authority advances while the dispatcher is waiting for the only installation slot.
            currentRevision.set(5L);
            busy.complete(null);
            foreground.get(2, TimeUnit.SECONDS);
            assertThat(applied.await(2, TimeUnit.SECONDS)).isTrue();
            verify(store, never()).markDelivered(anyLong(), anyString());
            publishing.complete(null);
            assertThat(replay.get(2, TimeUnit.SECONDS).delivered()).isOne();
            verify(store).markDelivered(3L, "lease");
            verify(store, never()).markFailed(anyLong(), anyString(), anyString(), anyInt(), anyLong());
        } finally {
            busy.complete(null);
            publishing.complete(null);
            workers.shutdownNow();
            assertThat(workers.awaitTermination(2, TimeUnit.SECONDS)).isTrue();
        }
    }

    private static ProcessAliasRecord record(String code, long revision) {
        return ProcessAliasRecord
            .builder()
            .namespace(NAMESPACE)
            .code(code)
            .alias(ALIAS)
            .stableVersion("v" + revision)
            .revision(revision)
            .updatedBy("actor")
            .updatedAt(1L)
            .build();
    }
}
