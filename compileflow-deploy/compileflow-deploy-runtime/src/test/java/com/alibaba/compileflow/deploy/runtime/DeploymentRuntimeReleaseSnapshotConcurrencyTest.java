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
package com.alibaba.compileflow.deploy.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.turbo.TurboFilter;
import ch.qos.logback.core.spi.FilterReply;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifact;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifactDigest;
import com.alibaba.compileflow.deploy.runtime.artifact.ProcessArtifactResolver;
import com.alibaba.compileflow.deploy.runtime.observability.DeploymentRuntimeMetrics;
import com.alibaba.compileflow.deploy.runtime.routing.DesiredRoutingState;
import com.alibaba.compileflow.deploy.runtime.routing.DesiredRoutingStateSubscriber;
import com.alibaba.compileflow.deploy.runtime.routing.LocalRoutingReconciler;
import com.alibaba.compileflow.deploy.runtime.routing.RoutingConvergenceSnapshot;
import com.alibaba.compileflow.deploy.runtime.version.ProcessArtifactRuntimeLoader;
import com.alibaba.compileflow.deploy.runtime.version.VersionRuntimeManager;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.core.routing.LocalRoutingState;
import com.alibaba.compileflow.engine.core.runtime.ProcessExecutionGraphPreparer;
import com.alibaba.compileflow.engine.core.runtime.ownership.ProcessRuntimeOwnership;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.Marker;

class DeploymentRuntimeReleaseSnapshotConcurrencyTest {
    @Test
    void releaseDiagnosticCanSnapshotWholeRuntimeWhileAnotherAliasIsRetiring() throws Exception {
        LocalRoutingState routing = new LocalRoutingState();
        ProcessRuntimeOwnership ownership = mock(ProcessRuntimeOwnership.class);
        when(ownership.usesInstalledVersionState(routing.getInstalledVersionState())).thenReturn(true);
        when(ownership.releaseOwned(anyString(), any(ProcessRef.Version.class)))
            .thenReturn(ProcessRuntimeOwnership.ReleaseOutcome.REMOVED);
        ProcessExecutionGraphPreparer graph = mock(ProcessExecutionGraphPreparer.class);
        when(graph.graphLimits()).thenReturn(new ProcessExecutionGraphPreparer.Limits(32, 128));
        ProcessArtifactRuntimeLoader loader =
                new ProcessArtifactRuntimeLoader(ownership, ignored -> List.of(), graph, new DeploymentRuntimeMetrics());
        ProcessArtifactResolver resolver = mock(ProcessArtifactResolver.class);
        ProcessRef.Version firstVersion = ProcessRef.version("default", "release.first", "v1");
        ProcessRef.Version secondVersion = ProcessRef.version("default", "release.second", "v1");
        when(resolver.resolve(firstVersion)).thenReturn(artifact(firstVersion));
        when(resolver.resolve(secondVersion)).thenReturn(artifact(secondVersion));

        ScheduledExecutorService retries = Executors.newSingleThreadScheduledExecutor(action -> {
            Thread worker = new Thread(null, action, "runtime-release-snapshot-retry", 0L, false);
            worker.setDaemon(true);
            return worker;
        });
        VersionRuntimeManager manager = new VersionRuntimeManager(resolver, loader, Runnable::run, retries, routing,
                java.time.Duration.ofMinutes(1), 4);
        TestSubscriber subscriber = new TestSubscriber();
        DeploymentRuntime runtime = new DeploymentRuntime(subscriber, manager, routing, Set.of());
        CompletableFuture<Void> firstFinished = new CompletableFuture<>();
        CompletableFuture<Void> secondFinished = new CompletableFuture<>();
        CountDownLatch releaseLogEntered = new CountDownLatch(1);
        CountDownLatch allowSnapshot = new CountDownLatch(1);
        CountDownLatch snapshotFinished = new CountDownLatch(1);
        AtomicReference<Throwable> diagnosticFailure = new AtomicReference<>();
        AtomicBoolean observedReleaseLog = new AtomicBoolean();
        Thread first = daemonTask("runtime-release-snapshot-first", () -> subscriber.emit(desired(firstVersion, true)),
                firstFinished);
        Thread second = daemonTask("runtime-release-snapshot-second",
                () -> subscriber.emit(desired(secondVersion, true)), secondFinished);
        LoggerContext logging = (LoggerContext) LoggerFactory.getILoggerFactory();
        TurboFilter diagnostic = new TurboFilter() {
            @Override
            public FilterReply decide(Marker marker, Logger logger, Level level, String format, Object[] arguments,
                    Throwable failure) {
                if (Thread.currentThread() == first
                        && logger.getName().equals(ProcessArtifactRuntimeLoader.class.getName())
                        && "Process runtime ownership released: result={}".equals(format)
                        && observedReleaseLog.compareAndSet(false, true)) {
                    releaseLogEntered.countDown();
                    try {
                        if (!allowSnapshot.await(5, TimeUnit.SECONDS)) {
                            throw new AssertionError("Test did not release the full-runtime diagnostic callback");
                        }
                        runtime.snapshot();
                    } catch (Throwable callbackFailure) {
                        diagnosticFailure.set(callbackFailure);
                    } finally {
                        snapshotFinished.countDown();
                    }
                }
                return FilterReply.NEUTRAL;
            }
        };
        diagnostic.start();
        try {
            runtime.start();
            subscriber.emit(desired(firstVersion, false));
            subscriber.emit(desired(secondVersion, false));
            assertThat(runtime.snapshot().getRouting().getLocalReadyAliasCount()).isEqualTo(2);
            assertThat(runtime.snapshot().getVersionRuntime().getRetainedRuntimeCount()).isEqualTo(2);

            logging.addTurboFilter(diagnostic);
            first.start();
            assertThat(releaseLogEntered.await(5, TimeUnit.SECONDS))
                .as("the first-party loader must reach its synchronous release diagnostic")
                .isTrue();
            second.start();
            awaitCompetingAliasOrCompletion(second, first, secondFinished);
            allowSnapshot.countDown();

            assertThat(snapshotFinished.await(2, TimeUnit.SECONDS))
                .as("full runtime diagnostics must not acquire another alias lock during release; first=%s; second=%s",
                        threadState(first), threadState(second))
                .isTrue();
            assertThat(diagnosticFailure).hasNullValue();
            firstFinished.get(5, TimeUnit.SECONDS);
            secondFinished.get(5, TimeUnit.SECONDS);
            DeploymentRuntimeSnapshot snapshot = runtime.snapshot();
            assertThat(snapshot.isStarted()).isTrue();
            assertThat(snapshot.getVersionRuntime().getRetainedRuntimeCount()).isZero();
            assertThat(snapshot.getVersionRuntime().getDemandedVersions()).isEmpty();
            assertThat(snapshot.getRouting().getDesiredAliasCount()).isZero();
            assertThat(snapshot.getRouting().getLocalReadyAliasCount()).isZero();
            assertThat(snapshot.getRouting().getPendingAliasCount()).isZero();
            assertThat(snapshot.getRouting().getFailedAliasCount()).isZero();
            assertThat(snapshot.getRouting().getAliases())
                .hasSize(2)
                .allSatisfy(alias -> {
                    assertThat(alias.getDesiredRevision()).isEqualTo(2L);
                    assertThat(alias.getLocalReadyRevision()).isEqualTo(2L);
                    assertThat(alias.isDesiredDeleted()).isTrue();
                    assertThat(alias.isLocalReadyDeleted()).isTrue();
                    assertThat(alias.getConvergenceState()).isEqualTo(
                            RoutingConvergenceSnapshot.ConvergenceState.LOCAL_READY);
                    assertThat(alias.getFailureReason()).isNull();
                });
        } finally {
            allowSnapshot.countDown();
            logging.getTurboFilterList().remove(diagnostic);
            diagnostic.stop();
            retries.shutdownNow();
            // A broken implementation leaves daemon callers in a non-interruptible monitor cycle.
            // Do not turn this bounded regression failure into an unbounded runtime.close().
            if ((first.getState() == Thread.State.NEW || firstFinished.isDone())
                    && (second.getState() == Thread.State.NEW || secondFinished.isDone())) {
                runtime.close();
            }
        }
    }

    private static void awaitCompetingAliasOrCompletion(Thread contender, Thread releaser,
            CompletableFuture<Void> completion) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            if (completion.isDone()) {
                return;
            }
            ThreadInfo info =
                    ManagementFactory.getThreadMXBean().getThreadInfo(new long[] {contender.getId()}, true, true)[0];
            if (info != null && info.getThreadState() == Thread.State.BLOCKED
                    && info.getLockOwnerId() == releaser.getId()
                    && holdsMonitor(info, LocalRoutingReconciler.class.getName() + "$DesiredAliasState")
                    && holdsMonitor(info, VersionRuntimeManager.class.getName() + "$OwnerState")) {
                // The second callback holds both business-state monitors while waiting on
                // the first releaser. No sleep or hash-map iteration order establishes this edge.
                return;
            }
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
        }
        throw new AssertionError("The competing alias did not reach release: " + threadState(contender));
    }

    private static boolean holdsMonitor(ThreadInfo info, String className) {
        return Arrays
            .stream(info.getLockedMonitors())
            .anyMatch(monitor -> monitor.getClassName().equals(className));
    }

    private static String threadState(Thread thread) {
        ThreadInfo info = ManagementFactory.getThreadMXBean().getThreadInfo(thread.getId(), 20);
        return info == null ? thread.getName() + " terminated" : info.toString();
    }

    private static Thread daemonTask(String name, Runnable action, CompletableFuture<Void> completion) {
        Thread thread = new Thread(null, () -> {
            try {
                action.run();
                completion.complete(null);
            } catch (Throwable failure) {
                completion.completeExceptionally(failure);
            }
        }, name, 0L, false);
        thread.setDaemon(true);
        return thread;
    }

    private static DesiredRoutingState desired(ProcessRef.Version version, boolean deleted) {
        return DesiredRoutingState
            .builder()
            .namespace(version.namespace())
            .code(version.code())
            .alias("production")
            .stableVersion(deleted ? null : version.version())
            .deleted(deleted)
            .revision(deleted ? 2L : 1L)
            .actor("snapshot-test")
            .updatedAt(deleted ? 2L : 1L)
            .build();
    }

    private static ProcessArtifact artifact(ProcessRef.Version version) {
        ProcessDefinition.Inline definition =
                ProcessDefinition.inline(ProcessModelType.TBBPM, version.code(), "<flow/>");
        return new ProcessArtifact(version, definition, ProcessArtifactDigest.compute(definition, Map.of()));
    }

    private static final class TestSubscriber implements DesiredRoutingStateSubscriber {
        private volatile Consumer<DesiredRoutingState> listener;

        @Override
        public void start(Consumer<DesiredRoutingState> onDesiredState) {
            listener = onDesiredState;
        }

        private void emit(DesiredRoutingState desired) {
            listener.accept(desired);
        }

        @Override
        public void stop() {
            listener = null;
        }

        @Override
        public void close() {
            stop();
        }
    }
}
