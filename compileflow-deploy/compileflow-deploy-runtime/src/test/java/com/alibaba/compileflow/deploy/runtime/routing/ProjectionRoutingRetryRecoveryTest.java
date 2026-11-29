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
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifact;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifactDigest;
import com.alibaba.compileflow.deploy.protocol.RoutingStateCodec;
import com.alibaba.compileflow.deploy.protocol.RoutingStateKeys;
import com.alibaba.compileflow.deploy.runtime.DeploymentRuntime;
import com.alibaba.compileflow.deploy.runtime.version.ProcessArtifactRuntimeLoader;
import com.alibaba.compileflow.deploy.runtime.version.VersionRuntimeManager;
import com.alibaba.compileflow.deploy.spi.projection.DeploymentProjectionStore;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.core.assembly.EngineAssembly;
import com.alibaba.compileflow.engine.core.routing.LocalRoutingState;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class ProjectionRoutingRetryRecoveryTest {
    private static final String NS = "projection-retry";
    private static final String CODE = "projection.retry.flow";
    private static final String ALIAS = "production";
    private static final String KEY = RoutingStateKeys.aliasState("compileflow.deployment.", NS, CODE, ALIAS);

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void identicalNotificationRecoversAfterAsyncInstallationAndRetrySchedulingFail(ProcessRuntimeMode mode)
            throws Exception {
        BlockingQueue<Runnable> installations = new LinkedBlockingQueue<>();
        AtomicInteger scheduleAttempts = new AtomicInteger();
        ScheduledThreadPoolExecutor retryScheduler = new ScheduledThreadPoolExecutor(1, task -> {
            Thread thread = new Thread(task, "projection-retry");
            thread.setDaemon(true);
            return thread;
        }) {
            @Override
            public ScheduledFuture<?> schedule(Runnable command, long delay, TimeUnit unit) {
                if (scheduleAttempts.incrementAndGet() == 1) {
                    throw new RejectedExecutionException("injected temporary retry rejection");
                }
                return super.schedule(command, delay, unit);
            }
        };
        LocalRoutingState routing = new LocalRoutingState();
        ProcessEngineConfig config = ProcessEngineConfig.builder().runtimeMode(mode).build();
        ProcessEngine engine = EngineAssembly.create(config, EngineAssembly.assemble(config, routing));
        AtomicInteger v2Attempts = new AtomicInteger();
        AtomicInteger v3Attempts = new AtomicInteger();
        VersionRuntimeManager manager = new VersionRuntimeManager(ref -> {
                    if ("v2".equals(ref.version()) && v2Attempts.incrementAndGet() == 1) {
                        throw new IllegalStateException("injected temporary artifact failure");
                    }
                    if ("v3".equals(ref.version())) {
                        v3Attempts.incrementAndGet();
                    }
                    ProcessDefinition.Inline definition = ProcessDefinition.inline(ProcessModelType.TBBPM, CODE,
                            "<bpm code=\"projection.retry.flow\"><start id=\"s\"><transition to=\"e\"/></start><end id=\"e\"/></bpm>");
                    return new ProcessArtifact(ref, definition, ProcessArtifactDigest.compute(definition, Map.of()));
                }, new ProcessArtifactRuntimeLoader(engine), installations::add, retryScheduler, routing,
                Duration.ofSeconds(1), 2);
        CapturedProjectionStore projectionStore = new CapturedProjectionStore();
        DeploymentRuntime runtime = new DeploymentRuntime(new ProjectionStoreRoutingStateSubscriber(projectionStore,
                        List.of(KEY), Duration.ofSeconds(1)), manager, routing, Set.of());
        try {
            runtime.start();
            projectionStore.emit(payload("v1", 1L));
            runNextInstallation(installations);
            assertState(runtime, 1L, 1L, RoutingConvergenceSnapshot.ConvergenceState.LOCAL_READY);

            String candidate = payload("v2", 2L);
            projectionStore.emit(candidate);
            projectionStore.emit(candidate);
            // Both callbacks have returned, but installation has not started. Its later failure must
            // not permanently suppress a legal repeat of this exact desired revision.
            assertThat(v2Attempts).hasValue(0);
            assertThat(installations).hasSize(1);
            assertState(runtime, 2L, 1L, RoutingConvergenceSnapshot.ConvergenceState.PENDING);
            runNextInstallation(installations);

            assertThat(v2Attempts).hasValue(1);
            assertThat(scheduleAttempts).hasValue(1);
            assertThat(retryScheduler.getQueue()).isEmpty();
            assertThat(installations).isEmpty();
            assertState(runtime, 2L, 1L, RoutingConvergenceSnapshot.ConvergenceState.FAILED);
            assertThat(routing.getInstalledVersionState().contains(NS, CODE, "v1")).isTrue();
            assertThat(routing.getInstalledVersionState().contains(NS, CODE, "v2")).isFalse();

            projectionStore.emit(payload("v3", 2L));
            assertState(runtime, 2L, 1L, RoutingConvergenceSnapshot.ConvergenceState.FAILED);
            assertThat(v3Attempts).hasValue(0);
            assertThat(scheduleAttempts).hasValue(1);
            assertThat(installations).isEmpty();

            projectionStore.emit(candidate);
            runNextInstallation(installations);

            assertThat(v2Attempts).hasValue(2);
            assertState(runtime, 2L, 2L, RoutingConvergenceSnapshot.ConvergenceState.LOCAL_READY);
            assertThat(routing.getAliasRouteState().resolve(NS, CODE, ALIAS))
                .hasValueSatisfying(alias -> assertThat(alias.stableVersion().version()).isEqualTo("v2"));
            assertThat(routing.getInstalledVersionState().contains(NS, CODE, "v2")).isTrue();
            assertThat(routing.getInstalledVersionState().contains(NS, CODE, "v1")).isFalse();

            projectionStore.emit(payload("v3", 2L));
            projectionStore.emit(candidate);
            assertState(runtime, 2L, 2L, RoutingConvergenceSnapshot.ConvergenceState.LOCAL_READY);
            assertThat(v2Attempts).hasValue(2);
            assertThat(v3Attempts).hasValue(0);
            assertThat(installations).isEmpty();
        } finally {
            try {
                runtime.close();
            } finally {
                retryScheduler.shutdownNow();
                try {
                    assertThat(retryScheduler.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
                } finally {
                    engine.close();
                }
            }
        }
    }

    private static String payload(String stableVersion, long revision) {
        return RoutingStateCodec.aliasStateJson(NS, CODE, ALIAS, stableVersion, null, null, revision, "test", revision);
    }

    private static void runNextInstallation(BlockingQueue<Runnable> installations) throws InterruptedException {
        Runnable installation = installations.poll(5, TimeUnit.SECONDS);
        assertThat(installation)
            .as("a legal repeated notification must restart failed convergence after the retry timer was lost")
            .isNotNull();
        installation.run();
    }

    private static void assertState(DeploymentRuntime runtime, long desiredRevision, long localReadyRevision,
            RoutingConvergenceSnapshot.ConvergenceState convergenceState) {
        assertThat(runtime.snapshot().getRouting().getAliases())
            .singleElement()
            .satisfies(alias -> {
                assertThat(alias.getDesiredRevision()).isEqualTo(desiredRevision);
                assertThat(alias.getLocalReadyRevision()).isEqualTo(localReadyRevision);
                assertThat(alias.getConvergenceState()).isEqualTo(convergenceState);
            });
    }

    private static final class CapturedProjectionStore implements DeploymentProjectionStore {
        private UpdateCallback callback;

        @Override
        public String read(String key, Duration timeout) {
            return null;
        }

        @Override
        public boolean compareAndSet(String key, String expectedContent, String content, String contentType,
                Duration timeout) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Subscription subscribe(String key, UpdateCallback updateCallback, Duration timeout) {
            callback = updateCallback;
            return () -> callback = null;
        }

        private void emit(String content) {
            callback.onUpdate(KEY, content);
        }
    }
}
