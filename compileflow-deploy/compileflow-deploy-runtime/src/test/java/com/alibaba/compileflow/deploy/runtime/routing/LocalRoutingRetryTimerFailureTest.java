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
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifact;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifactDigest;
import com.alibaba.compileflow.deploy.runtime.version.ProcessArtifactRuntimeLoader;
import com.alibaba.compileflow.deploy.runtime.version.VersionRuntimeManager;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.core.assembly.EngineAssembly;
import com.alibaba.compileflow.engine.core.routing.LocalRoutingState;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.awaitility.Awaitility;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class LocalRoutingRetryTimerFailureTest {
    private static final String NS = "retry-timer-failure";
    private static final String CODE = "retry.timer";

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void failedRetryTimerReleasesUnpublishedVersionsAndRetainsLastReadyVersion(ProcessRuntimeMode mode) throws Exception {
        LocalRoutingState routing = new LocalRoutingState();
        ProcessEngineConfig config = ProcessEngineConfig.builder().runtimeMode(mode).build();
        ProcessEngine engine = EngineAssembly.create(config, EngineAssembly.assemble(config, routing));
        ProcessArtifactRuntimeLoader loader = new ProcessArtifactRuntimeLoader(engine);
        CountDownLatch firstTimerEntered = new CountDownLatch(1);
        CountDownLatch releaseFirstTimer = new CountDownLatch(1);
        CountDownLatch rescheduleRejected = new CountDownLatch(1);
        AtomicInteger schedules = new AtomicInteger();
        RejectedExecutionException rejected = new RejectedExecutionException("injected timer handoff rejection");
        ScheduledThreadPoolExecutor retryScheduler = new ScheduledThreadPoolExecutor(1, task -> {
            Thread thread = new Thread(task, "retry-timer-handoff");
            thread.setDaemon(true);
            return thread;
        }) {
            @Override
            public ScheduledFuture<?> schedule(Runnable command, long delay, TimeUnit unit) {
                int scheduled = schedules.incrementAndGet();
                if (scheduled == 2) {
                    rescheduleRejected.countDown();
                    throw rejected;
                }
                if (scheduled == 1) {
                    return super.schedule(() -> {
                        firstTimerEntered.countDown();
                        await(releaseFirstTimer);
                        command.run();
                    }, delay, unit);
                }
                return super.schedule(command, delay, unit);
            }
        };
        AtomicInteger v3Attempts = new AtomicInteger();
        VersionRuntimeManager manager = new VersionRuntimeManager(ref -> {
                    if ("v3".equals(ref.version()) && v3Attempts.incrementAndGet() <= 2) {
                        throw new IllegalStateException("temporary artifact resolution failure");
                    }
                    ProcessDefinition.Inline definition = ProcessDefinition.inline(ProcessModelType.TBBPM, CODE,
                            "<bpm code=\"retry.timer\"><start id=\"s\"><transition to=\"e\"/></start><end id=\"e\"/></bpm>");
                    return new ProcessArtifact(ref, definition, ProcessArtifactDigest.compute(definition, Map.of()));
                }, loader, Runnable::run, retryScheduler, routing, Duration.ofSeconds(1), 2);
        LocalRoutingReconciler reconciler = new LocalRoutingReconciler(manager, routing, Set.of());
        try {
            reconciler.apply(route("production", "v1", 1L)).get(5, TimeUnit.SECONDS);
            assertThatThrownBy(() -> reconciler.apply(route("secondary", "v3", 1L)).get(5, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class)
                .hasCauseInstanceOf(IllegalStateException.class);
            assertThat(manager.snapshot().getBackedOffVersions())
                .singleElement()
                .satisfies(backoff -> assertThat(backoff.getRemainingMs()).isPositive());
            CompletableFuture<Void> waitingOwner = reconciler.apply(candidateRoute());
            assertThat(waitingOwner).isNotDone();
            assertThat(routing.getInstalledVersionState().contains(NS, CODE, "v1")).isTrue();
            assertThat(routing.getInstalledVersionState().contains(NS, CODE, "v2")).isTrue();
            assertThat(routing.getInstalledVersionState().contains(NS, CODE, "v3")).isFalse();
            assertThat(firstTimerEntered.await(5, TimeUnit.SECONDS)).isTrue();
            // The first timer is due but has not yet entered the manager. This independent owner
            // performs a second real failed attempt and extends the authoritative backoff deadline.
            assertThatThrownBy(() -> reconciler.apply(route("secondary", "v3", 1L)).get(5, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class)
                .hasCauseInstanceOf(IllegalStateException.class);
            assertThat(v3Attempts).hasValue(2);
            assertThat(schedules).hasValue(1);
            releaseFirstTimer.countDown();
            assertThat(rescheduleRejected.await(5, TimeUnit.SECONDS)).isTrue();
            // No ensureInstalled caller surrounds this schedule failure. Every affected observer
            // must become retryable instead of retaining a pending completion without a timer.
            assertThatThrownBy(() -> waitingOwner.get(2, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class)
                .cause()
                .isSameAs(rejected);
            assertThat(routing.getInstalledVersionState().contains(NS, CODE, "v1")).isTrue();
            Awaitility
                .await()
                .atMost(5, TimeUnit.SECONDS)
                .untilAsserted(() -> assertThat(routing.getInstalledVersionState().contains(NS, CODE, "v2"))
                    .as("Unpublished partial installations must be released after a timer failure")
                    .isFalse());
            assertThat(routing.getAliasRouteState().resolve(NS, CODE, "production"))
                .hasValueSatisfying(alias -> assertThat(alias.stableVersion().version()).isEqualTo("v1"));
            reconciler.apply(candidateRoute()).get(5, TimeUnit.SECONDS);
            assertThat(routing.getAliasRouteState().resolve(NS, CODE, "production"))
                .hasValueSatisfying(alias -> assertThat(alias.stableVersion().version()).isEqualTo("v2"));
            assertThat(routing.getInstalledVersionState().contains(NS, CODE, "v2")).isTrue();
            assertThat(routing.getInstalledVersionState().contains(NS, CODE, "v3")).isTrue();
            assertThat(routing.getInstalledVersionState().contains(NS, CODE, "v1")).isFalse();
        } finally {
            releaseFirstTimer.countDown();
            manager.close();
            retryScheduler.shutdownNow();
            assertThat(retryScheduler.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
            engine.close();
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted while coordinating retry timer", interrupted);
        }
    }

    private static DesiredRoutingState candidateRoute() {
        return DesiredRoutingState
            .builder()
            .namespace(NS)
            .code(CODE)
            .alias("production")
            .stableVersion("v2")
            .candidateVersion("v3")
            .candidateWeightBps(5_000)
            .deleted(false)
            .actor("test")
            .updatedAt(2L)
            .revision(2L)
            .build();
    }

    private static DesiredRoutingState route(String alias, String version, long revision) {
        return DesiredRoutingState
            .builder()
            .namespace(NS)
            .code(CODE)
            .alias(alias)
            .stableVersion(version)
            .deleted(false)
            .actor("test")
            .updatedAt(revision)
            .revision(revision)
            .build();
    }
}
