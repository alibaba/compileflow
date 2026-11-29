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
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifact;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifactDigest;
import com.alibaba.compileflow.deploy.api.artifact.ProcessCallBinding;
import com.alibaba.compileflow.deploy.runtime.artifact.ProcessArtifactResolver;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.core.routing.LocalRoutingState;
import com.alibaba.compileflow.engine.core.runtime.ProcessExecutionGraphPreparer;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class VersionRuntimeManagerCleanupSchedulingTest {
    private static final String NAMESPACE = "default";
    private static final String CODE = "cleanup.scheduling";
    private static final ProcessRef.Version ROOT = ProcessRef.version(NAMESPACE, CODE, "root");
    private static final ProcessRef.Version CHILD = ProcessRef.version(NAMESPACE, CODE, "child");

    @ParameterizedTest(name = "reconciliation recovers after thread factory Error={0}")
    @ValueSource(booleans = {false, true})
    void laterDemandCanRescheduleFailedOwnerReconciliation(boolean error) throws Exception {
        try (Fixture fixture = new Fixture(error, false)) {
            fixture.manager.ensureInstalled(demand("production", ROOT)).get(5, TimeUnit.SECONDS);

            assertThatThrownBy(() -> fixture.manager.ensureInstalled(demand("production")).get(5, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class)
                .cause()
                .isSameAs(fixture.factory.failure);
            assertThat(fixture.factory.attempts).hasValue(1);
            assertThat(fixture.manager.snapshot().getPendingReleaseVersions()).containsExactly(ROOT);

            fixture.manager.ensureInstalled(demand("production")).get(5, TimeUnit.SECONDS);

            assertThat(fixture.factory.attempts).hasValue(2);
            fixture.finishCleanup();
        }
    }

    @ParameterizedTest(name = "orphan release recovers after thread factory Error={0}")
    @ValueSource(booleans = {false, true})
    void laterDependencyReleaseCanRescheduleTheSameOrphan(boolean error) throws Exception {
        try (Fixture fixture = new Fixture(error, true)) {
            fixture.manager.ensureInstalled(demand("production", ROOT)).get(5, TimeUnit.SECONDS);

            assertThatThrownBy(() -> fixture.manager.ensureInstalled(demand("production")).get(5, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class)
                .cause()
                .isSameAs(fixture.factory.failure);
            assertThat(fixture.factory.attempts).hasValue(1);
            assertThat(fixture.manager.snapshot().getPendingReleaseVersions()).containsExactly(CHILD);
            assertThat(fixture.manager.snapshot().getRetainedRuntimeCount()).isEqualTo(1);
            // Public ownership handoff clears pending release while retaining the same child runtime.
            fixture.manager.ensureInstalled(demand("holder", CHILD)).get(5, TimeUnit.SECONDS);
            assertThat(fixture.manager.snapshot().getPendingReleaseVersions()).isEmpty();
            fixture.manager.ensureInstalled(demand("production", ROOT)).get(5, TimeUnit.SECONDS);
            fixture.manager.ensureInstalled(demand("holder")).get(5, TimeUnit.SECONDS);
            assertThat(fixture.factory.attempts).hasValue(1);

            fixture.manager.ensureInstalled(demand("production")).get(5, TimeUnit.SECONDS);

            assertThat(fixture.factory.attempts).hasValue(2);
            fixture.finishCleanup();
        }
    }

    private static AliasVersionDemand demand(String alias, ProcessRef.Version... versions) {
        return AliasVersionDemand.forAlias(NAMESPACE, CODE, alias, Set.of(versions));
    }

    private static ProcessArtifact artifact(ProcessRef.Version ref, boolean parent) {
        ProcessDefinition.Inline definition = ProcessDefinition.inline(ProcessModelType.TBBPM, CODE, "<flow/>");
        Map<String, ProcessRef.Version> targets = parent ? Map.of("child-call", CHILD) : Map.of();
        List<ProcessCallBinding> bindings = parent ? List.of(new ProcessCallBinding("child-call", CHILD)) : List.of();
        return new ProcessArtifact(ref, definition, ProcessArtifactDigest.compute(definition, targets), bindings);
    }

    private static final class Fixture implements AutoCloseable {
        private final RecoveringThreadFactory factory;
        private final ScheduledThreadPoolExecutor scheduler;
        private final LocalRoutingState routing = new LocalRoutingState();
        private final AtomicBoolean allowRelease = new AtomicBoolean();
        private final CountDownLatch released = new CountDownLatch(1);
        private final VersionRuntimeManager manager;

        private Fixture(boolean error, boolean parent) {
            factory = new RecoveringThreadFactory(error);
            scheduler = new ScheduledThreadPoolExecutor(1, factory);
            ProcessRef.Version failingKey = parent ? CHILD : ROOT;
            ProcessArtifactRuntimeLoader loader = mock(ProcessArtifactRuntimeLoader.class);
            when(loader.graphLimits()).thenReturn(new ProcessExecutionGraphPreparer.Limits(32, 128));
            when(loader.release(anyString(), anyString(), anyString())).thenAnswer(invocation -> {
                ProcessRef.Version key =
                        ProcessRef.version(invocation.getArgument(0), invocation.getArgument(1),
                                invocation.getArgument(2));
                if (key.equals(failingKey) && !allowRelease.get()) {
                    return ProcessArtifactRuntimeLoader.ReleaseResult.FAILED;
                }
                routing.getInstalledVersionState().markUninstalled(key.namespace(), key.code(), key.version());
                if (key.equals(failingKey)) {
                    released.countDown();
                }
                return ProcessArtifactRuntimeLoader.ReleaseResult.REMOVED;
            });
            ProcessArtifactResolver resolver = key -> artifact(key, parent && key.equals(ROOT));
            manager = new VersionRuntimeManager(resolver, loader, Runnable::run, scheduler, routing,
                    Duration.ofMillis(1), 2);
        }

        private void finishCleanup() throws Exception {
            allowRelease.set(true);
            factory.runRetries.countDown();
            assertThat(released.await(5, TimeUnit.SECONDS)).isTrue();
            // The single-worker fence observes manager bookkeeping after loader.release returns.
            scheduler.submit(() -> {}).get(5, TimeUnit.SECONDS);
            assertThat(manager.snapshot().getPendingReleaseVersions()).isEmpty();
            assertThat(manager.snapshot().getRetainedRuntimeCount()).isZero();
            assertThat(routing.getInstalledVersionState().list(NAMESPACE, CODE).orElse(Set.of())).isEmpty();
        }

        @Override
        public void close() {
            allowRelease.set(true);
            factory.runRetries.countDown();
            try {
                manager.close();
            } finally {
                scheduler.shutdownNow();
                try {
                    assertThat(scheduler.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError("cleanup scheduler termination was interrupted", interrupted);
                }
            }
        }
    }

    private static final class RecoveringThreadFactory implements ThreadFactory {
        private final Throwable failure;
        private final AtomicInteger attempts = new AtomicInteger();
        private final CountDownLatch runRetries = new CountDownLatch(1);

        private RecoveringThreadFactory(boolean error) {
            failure = error
                    ? new AssertionError("cleanup thread creation failed")
                    : new IllegalStateException("cleanup thread creation failed");
        }

        @Override
        public Thread newThread(Runnable task) {
            if (attempts.incrementAndGet() == 1) {
                if (failure instanceof RuntimeException runtimeFailure) {
                    throw runtimeFailure;
                }
                throw (Error) failure;
            }
            return new Thread(() -> {
                try {
                    // A failed schedule may leave a delayed task queued; it cannot mask a lost marker.
                    if (!runRetries.await(5, TimeUnit.SECONDS)) {
                        throw new AssertionError("cleanup retry worker was not released");
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError("cleanup retry worker was interrupted", interrupted);
                }
                task.run();
            }, "compileflow-cleanup-scheduling-test");
        }
    }
}
