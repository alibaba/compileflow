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
package com.alibaba.compileflow.deploy.runtime.version;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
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
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.slf4j.Marker;

class VersionRuntimeManagerReleaseSnapshotConcurrencyTest {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void releaseDiagnosticCanSnapshotWhileAnotherOwnerIsReleasing(boolean withdrawnFailure) throws Exception {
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
            Thread worker = new Thread(null, action, "release-snapshot-retry", 0L, false);
            worker.setDaemon(true);
            return worker;
        });
        VersionRuntimeManager manager = new VersionRuntimeManager(resolver, loader, Runnable::run, retries, routing,
                java.time.Duration.ofMinutes(1), 4);
        CompletableFuture<Void> firstFinished = new CompletableFuture<>();
        CompletableFuture<Void> secondFinished = new CompletableFuture<>();
        CountDownLatch releaseLogEntered = new CountDownLatch(1);
        CountDownLatch allowSnapshot = new CountDownLatch(1);
        CountDownLatch snapshotFinished = new CountDownLatch(1);
        AtomicReference<Throwable> diagnosticFailure = new AtomicReference<>();
        AtomicBoolean observedReleaseLog = new AtomicBoolean();
        Thread first = daemonTask("release-snapshot-first",
                () -> manager.ensureInstalled(demand(firstVersion, Set.of())).join(), firstFinished);
        Thread second = daemonTask("release-snapshot-second",
                () -> manager.ensureInstalled(demand(secondVersion, Set.of())).join(), secondFinished);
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
                            throw new AssertionError("Test did not release the diagnostic callback");
                        }
                        manager.snapshot();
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
            manager.ensureInstalled(demand(firstVersion, Set.of(firstVersion))).get(5, TimeUnit.SECONDS);
            manager.ensureInstalled(demand(secondVersion, Set.of(secondVersion))).get(5, TimeUnit.SECONDS);
            if (withdrawnFailure) {
                arrangeWithdrawnFailure(manager, resolver);
            }
            logging.addTurboFilter(diagnostic);
            first.start();
            assertThat(releaseLogEntered.await(5, TimeUnit.SECONDS))
                .as("the first-party loader must reach its synchronous release diagnostic")
                .isTrue();

            second.start();
            awaitCompetingOwnerOrCompletion(second, first, secondFinished);
            allowSnapshot.countDown();

            assertThat(snapshotFinished.await(2, TimeUnit.SECONDS))
                .as("release diagnostics must not invert OwnerState -> ownershipLock; first=%s; second=%s",
                        threadState(first), threadState(second))
                .isTrue();
            assertThat(diagnosticFailure).hasNullValue();
            firstFinished.get(5, TimeUnit.SECONDS);
            secondFinished.get(5, TimeUnit.SECONDS);
            assertThat(manager.snapshot().getRetainedRuntimeCount()).isZero();
            assertThat(manager.snapshot().getDemandedVersions()).isEmpty();
        } finally {
            allowSnapshot.countDown();
            logging.getTurboFilterList().remove(diagnostic);
            diagnostic.stop();
            retries.shutdownNow();
            // On the broken implementation the two daemon callers are in a monitor cycle.
            // Do not turn this bounded regression failure into an unbounded manager.close().
            if (firstFinished.isDone() && secondFinished.isDone()) {
                manager.close();
            }
        }
    }

    private static void arrangeWithdrawnFailure(VersionRuntimeManager manager, ProcessArtifactResolver resolver)
            throws Exception {
        ProcessRef.Version failedVersion = ProcessRef.version("default", "release.failed", "v1");
        when(resolver.resolve(failedVersion)).thenThrow(new IllegalStateException("artifact unavailable"));
        assertThatThrownBy(() -> manager
            .ensureInstalled(demand(failedVersion, Set.of(failedVersion)))
            .get(5, TimeUnit.SECONDS))
            .isInstanceOf(ExecutionException.class);
        assertThat(manager.snapshot().getBackedOffVersions())
            .extracting(VersionRuntimeManagerSnapshot.BackedOffVersion::getKey)
            .containsExactly(failedVersion);
        manager.ensureInstalled(demand(failedVersion, Set.of())).get(5, TimeUnit.SECONDS);
        assertThat(manager.snapshot().getBackedOffVersions()).isEmpty();
    }

    private static void awaitCompetingOwnerOrCompletion(Thread contender, Thread releaser,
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
                    && Arrays
                        .stream(info.getLockedMonitors())
                        .anyMatch(monitor -> monitor
                            .getClassName()
                            .equals(VersionRuntimeManager.class.getName() + "$OwnerState"))) {
                // The contender really holds its OwnerState while waiting for the releasing
                // thread. The regression does not rely on a sleep to guess this interleaving.
                return;
            }
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
        }
        throw new AssertionError("The competing owner did not reach release: " + threadState(contender));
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

    private static AliasVersionDemand demand(ProcessRef.Version version, Set<ProcessRef.Version> demanded) {
        return AliasVersionDemand.forAlias(version.namespace(), version.code(), "production", demanded);
    }

    private static ProcessArtifact artifact(ProcessRef.Version version) {
        ProcessDefinition.Inline definition =
                ProcessDefinition.inline(ProcessModelType.TBBPM, version.code(), "<flow/>");
        return new ProcessArtifact(version, definition, ProcessArtifactDigest.compute(definition, Map.of()));
    }
}
