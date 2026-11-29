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
package com.alibaba.compileflow.engine.core.routing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class InstalledVersionStateTest {
    private InstalledVersionState snapshot;

    @BeforeEach
    void setUp() {
        snapshot = new InstalledVersionState();
    }

    @Test
    void markUninstalledShouldRemoveExistingVersion() {
        snapshot.markInstalled("default", "order.flow", "v1");
        assertThat(snapshot.contains("default", "order.flow", "v1")).isTrue();

        boolean removed = snapshot.markUninstalled("default", "order.flow", "v1");

        assertThat(removed).isTrue();
        assertThat(snapshot.contains("default", "order.flow", "v1")).isFalse();
    }

    @Test
    void markUninstalledShouldReturnFalseWhenVersionNotPresent() {
        boolean removed = snapshot.markUninstalled("default", "order.flow", "v1");

        assertThat(removed).isFalse();
    }

    @Test
    void markUninstalledShouldCleanupEmptySet() {
        snapshot.markInstalled("default", "order.flow", "v1");

        snapshot.markUninstalled("default", "order.flow", "v1");

        assertThat(snapshot.list("default", "order.flow")).isNotPresent();
    }

    @Test
    void markUninstalledShouldPreserveOtherVersions() {
        snapshot.markInstalled("default", "order.flow", "v1");
        snapshot.markInstalled("default", "order.flow", "v2");

        boolean removed = snapshot.markUninstalled("default", "order.flow", "v1");

        assertThat(removed).isTrue();
        assertThat(snapshot.contains("default", "order.flow", "v1")).isFalse();
        assertThat(snapshot.contains("default", "order.flow", "v2")).isTrue();
    }

    @Test
    void explicitNamespaceShouldRejectNull() {
        assertThatThrownBy(() -> snapshot.markInstalled(null, "order.flow", "v1"))
            .isInstanceOf(NullPointerException.class)
            .hasMessage("namespace");
    }

    @Test
    void invalidIdentityShouldFailFast() {
        snapshot.markInstalled("default", "order.flow", "v1");

        assertThatThrownBy(() -> snapshot.markUninstalled("default", "", "v1"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("code");
        assertThatThrownBy(() -> snapshot.markUninstalled("default", "order.flow", ""))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("version");
        assertThat(snapshot.contains("default", "order.flow", "v1")).isTrue();
    }

    @Test
    void withdrawingOneExactVersionPreservesOtherNamespacesCodesAndVersions() {
        snapshot.markInstalled("default", "order.flow", "v1");
        snapshot.markInstalled("default", "order.flow", "v2");
        snapshot.markInstalled("default", "payment.flow", "v1");
        snapshot.markInstalled("other", "order.flow", "v1");

        assertThat(snapshot.markUninstalled("default", "order.flow", "v1")).isTrue();
        assertThat(snapshot.markUninstalled("default", "order.flow", "v1")).isFalse();
        assertThat(snapshot.list("default", "order.flow")).contains(Set.of("v2"));
        assertThat(snapshot.contains("default", "payment.flow", "v1")).isTrue();
        assertThat(snapshot.contains("other", "order.flow", "v1")).isTrue();
        assertThat(snapshot.markUninstalled("default", "order.flow", "v2")).isTrue();
        assertThat(snapshot.list("default", "order.flow")).isEmpty();
    }

    @Test
    void concurrentUnloadShouldBeSafe() throws Exception {
        for (int i = 0; i < 100; i++) {
            snapshot.markInstalled("default", "order.flow", "v" + i);
        }

        ExecutorService workers = Executors.newFixedThreadPool(10);
        try {
            List<Future<?>> removals = new ArrayList<>();
            for (int t = 0; t < 10; t++) {
                int start = t * 10;
                removals.add(workers.submit(() -> {
                    for (int i = start; i < start + 10; i++) {
                        assertThat(snapshot.markUninstalled("default", "order.flow", "v" + i)).isTrue();
                    }
                }));
            }
            for (Future<?> removal : removals) {
                removal.get(10, TimeUnit.SECONDS);
            }
        } finally {
            workers.shutdownNow();
            assertThat(workers.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }

        assertThat(snapshot.list("default", "order.flow")).isEmpty();
    }

    @Test
    void versionShouldRejectSurroundingWhitespace() {
        assertThatThrownBy(() -> snapshot.markInstalled("default", "order.flow", "  v1  "))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("whitespace");
    }

    @Test
    void lifecycleTestDeployAndUnload() {
        String ns = "default";
        String code = "order.flow";

        snapshot.markInstalled(ns, code, "v1");
        assertThat(snapshot.contains(ns, code, "v1")).isTrue();

        snapshot.markInstalled(ns, code, "v2");
        assertThat(snapshot.contains(ns, code, "v2")).isTrue();
        Optional<Set<String>> versions = snapshot.list(ns, code);
        assertThat(versions).isPresent();
        assertThat(versions.get()).containsExactlyInAnyOrder("v1", "v2");

        boolean removed = snapshot.markUninstalled(ns, code, "v1");
        assertThat(removed).isTrue();
        assertThat(snapshot.contains(ns, code, "v1")).isFalse();
        assertThat(snapshot.contains(ns, code, "v2")).isTrue();

        snapshot.markInstalled(ns, code, "v3");

        snapshot.markUninstalled(ns, code, "v3");
        assertThat(snapshot.contains(ns, code, "v3")).isFalse();
        versions = snapshot.list(ns, code);
        assertThat(versions).isPresent();
        assertThat(versions.get()).containsExactly("v2");
    }

    @Test
    void listReturnsAnImmutablePointInTimeSnapshot() {
        snapshot.markInstalled("default", "order.flow", "v1");

        Set<String> observed = snapshot.list("default", "order.flow").orElseThrow();
        snapshot.markInstalled("default", "order.flow", "v2");

        assertThat(observed).containsExactly("v1");
        assertThat(snapshot.list("default", "order.flow").orElseThrow()).containsExactlyInAnyOrder("v1", "v2");
        assertThatThrownBy(() -> observed.add("v3")).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void releaseOperationRunsEvenWhenReadinessIsAbsent() {
        InstalledVersionState state = new InstalledVersionState();
        AtomicInteger releases = new AtomicInteger();

        assertThat(state.markUninstalledIf("default", "orders", "v1", () -> {
            releases.incrementAndGet();
            return true;
        })).isFalse();

        assertThat(releases.get()).isEqualTo(1);
        assertThat(state.isEmpty()).isTrue();
    }

    @Test
    void installationConditionRunsEvenWhenTheVersionIsAlreadyReady() {
        InstalledVersionState state = new InstalledVersionState();
        AtomicInteger validations = new AtomicInteger();
        state.markInstalled("default", "orders", "v1");

        state.markInstalledIf("default", "orders", "v1", () -> {
            validations.incrementAndGet();
            return true;
        });
        state.markInstalledIf("default", "orders", "v2", () -> false);

        assertThat(validations.get()).isEqualTo(1);
        assertThat(state.contains("default", "orders", "v1")).isTrue();
        assertThat(state.contains("default", "orders", "v2")).isFalse();
    }

    @Test
    void installationWaitsForAnInProgressRuntimeRelease() throws Exception {
        InstalledVersionState state = new InstalledVersionState();
        state.markInstalled("default", "orders", "v1");
        CountDownLatch releaseEntered = new CountDownLatch(1);
        CountDownLatch finishRelease = new CountDownLatch(1);
        FutureTask<Boolean> release =
                new FutureTask<>(() -> state.markUninstalledIf("default", "orders", "v1", () -> {
            releaseEntered.countDown();
            await(finishRelease);
            return true;
        }));
        FutureTask<Void> install = new FutureTask<>(() -> {
            state.markInstalled("default", "orders", "v1");
            return null;
        });
        Thread releasing = new Thread(release, "readiness-release");
        Thread installing = new Thread(install, "readiness-install");
        releasing.start();
        try {
            assertThat(releaseEntered.await(10, TimeUnit.SECONDS)).isTrue();
            installing.start();
            long started = System.nanoTime();
            while (!install.isDone() && installing.getState() != Thread.State.BLOCKED
                    && System.nanoTime() - started < TimeUnit.SECONDS.toNanos(10)) {
                Thread.yield();
            }
            assertThat(install.isDone()).as("Installation must wait for the release operation").isFalse();
            assertThat(installing.getState()).isEqualTo(Thread.State.BLOCKED);

            finishRelease.countDown();
            assertThat(release.get(10, TimeUnit.SECONDS)).isTrue();
            install.get(10, TimeUnit.SECONDS);

            assertThat(state.contains("default", "orders", "v1")).isTrue();
        } finally {
            finishRelease.countDown();
            releasing.join(10_000);
            installing.join(10_000);
            assertThat(releasing.isAlive()).isFalse();
            assertThat(installing.isAlive()).isFalse();
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new AssertionError(failure);
        }
    }
}
