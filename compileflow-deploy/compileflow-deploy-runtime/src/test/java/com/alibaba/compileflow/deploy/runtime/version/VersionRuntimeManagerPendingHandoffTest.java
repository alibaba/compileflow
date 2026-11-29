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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifact;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifactDigest;
import com.alibaba.compileflow.deploy.runtime.artifact.ProcessArtifactResolver;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.core.routing.LocalRoutingState;
import com.alibaba.compileflow.engine.core.runtime.ProcessExecutionGraphPreparer;
import java.io.Serial;
import java.lang.reflect.Field;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class VersionRuntimeManagerPendingHandoffTest {
    @ParameterizedTest(name = "active drainer waits before exit: {0}")
    @ValueSource(booleans = {false, true})
    void capacityReleasedBeforeEnqueueStillInstallsPendingDemand(boolean pauseDrainerBeforeExit) throws Exception {
        ProcessArtifactResolver resolver = mock(ProcessArtifactResolver.class);
        ProcessArtifactRuntimeLoader loader = mock(ProcessArtifactRuntimeLoader.class);
        when(loader.graphLimits()).thenReturn(new ProcessExecutionGraphPreparer.Limits(32, 128));
        when(loader.release(anyString(), anyString(), anyString()))
            .thenReturn(ProcessArtifactRuntimeLoader.ReleaseResult.REMOVED);
        ProcessRef.Version firstKey = key("v1");
        ProcessRef.Version secondKey = key("v2");
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch allowFirst = new CountDownLatch(1);
        when(resolver.resolve(any(ProcessRef.Version.class))).thenAnswer(invocation -> {
            ProcessRef.Version requested = invocation.getArgument(0);
            if (requested.equals(firstKey)) {
                firstStarted.countDown();
                await(allowFirst);
            }
            return artifact(requested);
        });
        ExecutorService executor = Executors.newSingleThreadExecutor();
        ExecutorService caller = Executors.newSingleThreadExecutor();
        VersionRuntimeManager manager = VersionRuntimeManager.withOwnedRetryScheduler(resolver, loader, executor,
                new LocalRoutingState(), Duration.ofHours(1), 1);
        PausingPendingQueue pending = new PausingPendingQueue(pauseDrainerBeforeExit);
        Field pendingOwners = VersionRuntimeManager.class.getDeclaredField("pendingOwners");
        pendingOwners.setAccessible(true);
        pendingOwners.set(manager, pending);
        try {
            CompletableFuture<Void> first = manager.ensureInstalled(demand("first", firstKey));
            assertThat(firstStarted.await(5, TimeUnit.SECONDS)).isTrue();
            Future<CompletableFuture<Void>> secondSubmission =
                    caller.submit(() -> manager.ensureInstalled(demand("second", secondKey)));
            // The second owner has observed exhausted capacity, but has not reached the queue.
            assertThat(pending.beforeAdd.await(5, TimeUnit.SECONDS)).isTrue();
            allowFirst.countDown();
            assertThat(pending.afterEmptyPoll.await(5, TimeUnit.SECONDS)).isTrue();
            if (!pauseDrainerBeforeExit) {
                // Finish the old drainer before enqueue: there will be no later completion to wake us.
                first.get(5, TimeUnit.SECONDS);
            }
            assertThat(manager.snapshot().getInflightCount()).isZero();
            assertThat(manager.snapshot().getInflightAvailablePermits()).isEqualTo(1);

            pending.allowAdd.countDown();
            CompletableFuture<Void> second = secondSubmission.get(5, TimeUnit.SECONDS);
            if (pauseDrainerBeforeExit) {
                // The enqueue-side drain loses its CAS to the existing drainer, which must recheck.
                assertThat(second).isNotDone();
                pending.allowEmptyPoll.countDown();
            }
            CompletableFuture.allOf(first, second).get(5, TimeUnit.SECONDS);
            executor.submit(() -> {}).get(5, TimeUnit.SECONDS);

            verify(resolver).resolve(firstKey);
            verify(resolver).resolve(secondKey);
            verify(loader, times(2)).load(any(ProcessArtifact.class));
            assertThat(manager.snapshot().getInflightCount()).isZero();
            assertThat(manager.snapshot().getInflightAvailablePermits()).isEqualTo(1);
            assertThat(manager.snapshot().getRetainedRuntimeCount()).isEqualTo(2);
        } finally {
            allowFirst.countDown();
            pending.allowAdd.countDown();
            pending.allowEmptyPoll.countDown();
            manager.close();
            caller.shutdownNow();
            executor.shutdownNow();
            assertThat(caller.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted while coordinating pending demand", interrupted);
        }
    }

    private static ProcessRef.Version key(String version) {
        return ProcessRef.version("default", "pending.handoff", version);
    }

    private static AliasVersionDemand demand(String alias, ProcessRef.Version key) {
        return AliasVersionDemand.forAlias(key.namespace(), key.code(), alias, Set.of(key));
    }

    private static ProcessArtifact artifact(ProcessRef.Version key) {
        ProcessDefinition.Inline definition = ProcessDefinition.inline(ProcessModelType.TBBPM, key.code(), "<flow/>");
        return new ProcessArtifact(key, definition, ProcessArtifactDigest.compute(definition, Map.of()));
    }

    // This coordination fixture does not support serialization.
    @SuppressWarnings("serial")
    private static final class PausingPendingQueue extends ConcurrentLinkedQueue<String> {
        @Serial
        private static final long serialVersionUID = 1L;
        private final CountDownLatch beforeAdd = new CountDownLatch(1);
        private final CountDownLatch allowAdd = new CountDownLatch(1);
        private final CountDownLatch afterEmptyPoll = new CountDownLatch(1);
        private final CountDownLatch allowEmptyPoll;
        private final AtomicBoolean pauseFirstAdd = new AtomicBoolean(true);
        private final AtomicBoolean pauseFirstEmptyPoll = new AtomicBoolean(true);

        private PausingPendingQueue(boolean pauseDrainerBeforeExit) {
            allowEmptyPoll = new CountDownLatch(pauseDrainerBeforeExit ? 1 : 0);
        }

        @Override
        public boolean add(String owner) {
            if (pauseFirstAdd.compareAndSet(true, false)) {
                beforeAdd.countDown();
                await(allowAdd);
            }
            return super.add(owner);
        }

        @Override
        public String poll() {
            String owner = super.poll();
            if (owner == null && pauseFirstEmptyPoll.compareAndSet(true, false)) {
                afterEmptyPoll.countDown();
                await(allowEmptyPoll);
            }
            return owner;
        }
    }
}
