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
package com.alibaba.compileflow.benchmarks;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.atMost;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.alibaba.compileflow.durable.postgres.PostgresDurableStore;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import java.lang.reflect.InvocationTargetException;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class DurablePostgresBoundaryBenchmarkTest {
    @Test
    void invalidSnapshotSizeIsRejectedBeforeAnyDatabaseConfigurationOrCleanup() {
        var database = new DurablePostgresBoundaryBenchmark.DatabaseState();
        for (int invalid : new int[] {-1, 0, DurableStore.Envelope.MAX_PAYLOAD_BYTES + 1}) {
            database.snapshotBytes = invalid;
            assertThatThrownBy(database::setup).isInstanceOf(IllegalArgumentException.class).hasMessageContaining(
                    "snapshotBytes");
        }
    }

    @Test
    void creatingWorkerRetriesIfAnotherWorkerClaimsTheCreatedRun() throws Exception {
        PostgresDurableStore store = mock(PostgresDurableStore.class);
        DurableStore.RunClaim claim = mock(DurableStore.RunClaim.class);
        AtomicReference<DurableStore.RunClaim> runnable = new AtomicReference<>();
        CountDownLatch inserted = new CountDownLatch(1), stolen = new CountDownLatch(1);
        when(store.claimRun(any())).thenAnswer(ignored -> Optional.ofNullable(runnable.getAndSet(null)));
        when(store.start(any())).thenAnswer(ignored -> {
            runnable.set(claim);
            inserted.countDown();
            if (!stolen.await(5, TimeUnit.SECONDS)) {
                throw new AssertionError("competing claim did not happen");
            }
            return null;
        });
        var database = database(store);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<Object> first = executor.submit(() -> claim(database));
            assertThat(inserted.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(claim(database)).isSameAs(claim);
            stolen.countDown();
            assertThat(first.get(5, TimeUnit.SECONDS)).isSameAs(claim);
            verify(store, times(2)).start(any());
        } finally {
            stolen.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void persistentContentionHasABoundedDiagnosticFailure() throws Exception {
        PostgresDurableStore store = mock(PostgresDurableStore.class);
        when(store.claimRun(any())).thenReturn(Optional.empty());
        var database = database(store);
        assertThatThrownBy(() -> claim(database))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("Benchmark setup could not acquire a Run after");
        verify(store, atLeastOnce()).claimRun(any());
        verify(store, atMost(256)).claimRun(any());
        verify(store, atMost(255)).start(any());
    }

    @Test
    void effectAcquisitionRetriesAnEmptyConcurrentClaim() throws Exception {
        PostgresDurableStore store = mock(PostgresDurableStore.class);
        DurableStore.EffectClaim claim = mock(DurableStore.EffectClaim.class);
        when(store.claimEffect(any())).thenReturn(Optional.empty()).thenReturn(Optional.of(claim));
        assertThat(claimEffect(database(store))).isSameAs(claim);
        verify(store, times(2)).claimEffect(any());
    }

    @Test
    void effectAcquisitionDoesNotHidePersistentEmptyClaims() throws Exception {
        PostgresDurableStore store = mock(PostgresDurableStore.class);
        when(store.claimEffect(any())).thenReturn(Optional.empty());
        assertThatThrownBy(() -> claimEffect(database(store)))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("Benchmark could not acquire an Effect (RECONCILE)");
        verify(store, atLeastOnce()).claimEffect(any());
        verify(store, atMost(256)).claimEffect(any());
    }

    @Test
    void measuredRunAcquisitionRetriesWithoutCreatingAnotherRun() throws Exception {
        PostgresDurableStore store = mock(PostgresDurableStore.class);
        DurableStore.RunClaim claim = mock(DurableStore.RunClaim.class);
        when(store.claimRun(any())).thenReturn(Optional.empty()).thenReturn(Optional.of(claim));
        assertThat(invoke(database(store), "claimExistingRun")).isSameAs(claim);
        verify(store, times(2)).claimRun(any());
        verify(store, never()).start(any());
    }

    @Test
    void measuredOutboxAcquisitionRetriesAnEmptyClaim() throws Exception {
        PostgresDurableStore store = mock(PostgresDurableStore.class);
        DurableStore.OutboxClaim claim = mock(DurableStore.OutboxClaim.class);
        when(store.claimOutbox(any())).thenReturn(Optional.empty()).thenReturn(Optional.of(claim));
        assertThat(invoke(database(store), "claimOutbox")).isSameAs(claim);
        verify(store, times(2)).claimOutbox(any());
    }

    @Test
    void measuredAcquisitionsPreserveInterruptionAndDoNotClaim() throws Exception {
        PostgresDurableStore store = mock(PostgresDurableStore.class);
        var database = database(store);
        Thread.currentThread().interrupt();
        try {
            assertThatThrownBy(() -> invoke(database, "claimExistingRun"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("acquisition interrupted");
            assertThatThrownBy(() -> claimEffect(database))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("acquisition interrupted");
            assertThatThrownBy(() -> invoke(database, "claimOutbox"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("acquisition interrupted");
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
        verify(store, never()).claimRun(any());
        verify(store, never()).claimEffect(any());
        verify(store, never()).claimOutbox(any());
    }

    @Test
    void measuredRunAndOutboxAcquisitionFailAfterBoundedEmptyClaims() throws Exception {
        PostgresDurableStore store = mock(PostgresDurableStore.class);
        when(store.claimRun(any())).thenReturn(Optional.empty());
        when(store.claimOutbox(any())).thenReturn(Optional.empty());
        var database = database(store);
        assertThatThrownBy(() -> invoke(database, "claimExistingRun"))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("Benchmark could not acquire a Run");
        assertThatThrownBy(() -> invoke(database, "claimOutbox"))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("Benchmark could not acquire an Outbox delivery");
        verify(store, atLeastOnce()).claimRun(any());
        verify(store, atMost(256)).claimRun(any());
        verify(store, never()).start(any());
        verify(store, atLeastOnce()).claimOutbox(any());
        verify(store, atMost(256)).claimOutbox(any());
    }

    private static Object invoke(DurablePostgresBoundaryBenchmark.DatabaseState database, String operation)
            throws Exception {
        var method = database.getClass().getDeclaredMethod(operation);
        method.setAccessible(true);
        try {
            return method.invoke(database);
        } catch (InvocationTargetException failure) {
            if (failure.getCause() instanceof Exception exception) {
                throw exception;
            }
            if (failure.getCause() instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException(failure.getCause());
        }
    }

    private static Object claimEffect(DurablePostgresBoundaryBenchmark.DatabaseState database) throws Exception {
        var method = database.getClass().getDeclaredMethod("claimEffect", DurableStore.EffectOperation.class);
        method.setAccessible(true);
        try {
            return method.invoke(database, DurableStore.EffectOperation.RECONCILE);
        } catch (InvocationTargetException failure) {
            if (failure.getCause() instanceof Exception exception) {
                throw exception;
            }
            if (failure.getCause() instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException(failure.getCause());
        }
    }

    private static DurablePostgresBoundaryBenchmark.DatabaseState database(PostgresDurableStore store) throws Exception {
        var database = new DurablePostgresBoundaryBenchmark.DatabaseState();
        database.snapshotBytes = 16384;
        var field = database.getClass().getDeclaredField("store");
        field.setAccessible(true);
        field.set(database, store);
        return database;
    }

    private static Object claim(DurablePostgresBoundaryBenchmark.DatabaseState database) throws Exception {
        var method = database.getClass().getDeclaredMethod("claimOrCreate");
        method.setAccessible(true);
        try {
            return method.invoke(database);
        } catch (InvocationTargetException failure) {
            if (failure.getCause() instanceof Exception exception) {
                throw exception;
            }
            if (failure.getCause() instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException(failure.getCause());
        }
    }
}
