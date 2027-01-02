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
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifact;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifactDigest;
import com.alibaba.compileflow.deploy.runtime.artifact.ProcessArtifactResolver;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.core.routing.LocalRoutingState;
import com.alibaba.compileflow.engine.core.runtime.call.ProcessCallGraphPreparer;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class VersionRuntimeManagerPendingSubmissionFailureTest {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void onePendingSubmissionFailureDoesNotStrandTheNextAcceptedOwner(boolean error) throws Exception {
        Throwable failure = error
                ? new AssertionError("second worker creation failed")
                : new IllegalStateException("second worker creation failed");
        AtomicInteger threadCreations = new AtomicInteger();
        ThreadPoolExecutor executor =
                new ThreadPoolExecutor(2, 2, 0, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>(), task -> {
            if (threadCreations.incrementAndGet() == 2) {
                if (failure instanceof RuntimeException runtimeFailure) {
                    throw runtimeFailure;
                }
                throw (Error) failure;
            }
            return new Thread(task, "compileflow-pending-submission-failure");
        });
        CountDownLatch firstResolution = new CountDownLatch(1);
        CountDownLatch finishFirst = new CountDownLatch(1);
        ProcessRef.Version firstKey = key("v1");
        ProcessRef.Version failedKey = key("v2");
        ProcessRef.Version trailingKey = key("v3");
        ProcessArtifactResolver resolver = mock(ProcessArtifactResolver.class);
        ProcessArtifactRuntimeLoader loader = mock(ProcessArtifactRuntimeLoader.class);
        when(loader.graphLimits()).thenReturn(new ProcessCallGraphPreparer.Limits(32, 128));
        when(loader.release(anyString(), anyString(), anyString()))
            .thenReturn(ProcessArtifactRuntimeLoader.ReleaseResult.REMOVED);
        when(resolver.resolve(any(ProcessRef.Version.class))).thenAnswer(invocation -> {
            ProcessRef.Version requested = invocation.getArgument(0);
            if (requested.equals(firstKey)) {
                firstResolution.countDown();
                assertThat(finishFirst.await(5, TimeUnit.SECONDS)).isTrue();
            }
            return artifact(requested);
        });
        VersionRuntimeManager manager = VersionRuntimeManager.withOwnedRetryScheduler(resolver, loader, executor,
                new LocalRoutingState(), Duration.ofMinutes(1), 1);
        try {
            CompletableFuture<Void> first = manager.ensureInstalled(demand("first", firstKey));
            assertThat(firstResolution.await(5, TimeUnit.SECONDS)).isTrue();
            CompletableFuture<Void> failed = manager.ensureInstalled(demand("failed", failedKey));
            CompletableFuture<Void> trailing = manager.ensureInstalled(demand("trailing", trailingKey));
            assertThat(failed).isNotDone();
            assertThat(trailing).isNotDone();
            finishFirst.countDown();
            first.get(5, TimeUnit.SECONDS);
            assertThat(failed
                .handle((ignored, caught) -> caught)
                .get(5, TimeUnit.SECONDS))
                .isInstanceOf(CompletionException.class)
                .cause()
                .isSameAs(failure);
            // A free permit alone is insufficient if the drainer abandoned its remaining queue.
            trailing.get(2, TimeUnit.SECONDS);
            verify(resolver, never()).resolve(failedKey);
            verify(resolver).resolve(trailingKey);
            assertThat(manager.snapshot().getInflightCount()).isZero();
            assertThat(manager.snapshot().getInflightAvailablePermits()).isOne();
        } finally {
            finishFirst.countDown();
            manager.close();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void oneRetrySubmissionFailureDoesNotAbortOtherAcceptedOwners(boolean error) throws Exception {
        Throwable submissionFailure = error
                ? new AssertionError("retry worker creation failed")
                : new IllegalStateException("retry worker creation failed");
        AtomicInteger threadCreations = new AtomicInteger();
        ThreadPoolExecutor executor =
                new ThreadPoolExecutor(2, 2, 0, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>(), task -> {
            if (threadCreations.incrementAndGet() == 2) {
                if (submissionFailure instanceof RuntimeException runtimeFailure) {
                    throw runtimeFailure;
                }
                throw (Error) submissionFailure;
            }
            return new Thread(task, "compileflow-retry-submission-failure");
        });
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
        CountDownLatch firstResolution = new CountDownLatch(1);
        CountDownLatch failFirst = new CountDownLatch(1);
        CountDownLatch published = new CountDownLatch(1);
        AtomicInteger resolutions = new AtomicInteger();
        IllegalStateException initialFailure = new IllegalStateException("initial resolution failed");
        ProcessRef.Version sharedKey = key("shared");
        ProcessArtifactResolver resolver = mock(ProcessArtifactResolver.class);
        ProcessArtifactRuntimeLoader loader = mock(ProcessArtifactRuntimeLoader.class);
        when(loader.graphLimits()).thenReturn(new ProcessCallGraphPreparer.Limits(32, 128));
        when(loader.release(anyString(), anyString(), anyString()))
            .thenReturn(ProcessArtifactRuntimeLoader.ReleaseResult.REMOVED);
        when(resolver.resolve(any(ProcessRef.Version.class))).thenAnswer(invocation -> {
            if (resolutions.incrementAndGet() == 1) {
                firstResolution.countDown();
                assertThat(failFirst.await(5, TimeUnit.SECONDS)).isTrue();
                throw initialFailure;
            }
            return artifact(invocation.getArgument(0));
        });
        LocalRoutingState routing = new LocalRoutingState();
        VersionRuntimeManager manager =
                new VersionRuntimeManager(resolver, loader, executor, scheduler, routing, Duration.ofMillis(1), 1);
        try {
            BooleanSupplier publish = () -> {
                published.countDown();
                return true;
            };
            CompletableFuture<Void> first = manager.ensureInstalled(demand("first", sharedKey), publish);
            assertThat(firstResolution.await(5, TimeUnit.SECONDS)).isTrue();
            CompletableFuture<Void> second = manager.ensureInstalled(demand("second", sharedKey), publish);
            failFirst.countDown();
            assertThat(first
                .handle((ignored, caught) -> caught)
                .get(5, TimeUnit.SECONDS))
                .isInstanceOf(CompletionException.class)
                .cause()
                .isSameAs(initialFailure);
            assertThat(second
                .handle((ignored, caught) -> caught)
                .get(5, TimeUnit.SECONDS))
                .isInstanceOf(CompletionException.class)
                .cause()
                .isSameAs(initialFailure);
            // Both demands remain accepted after their original attempt fails. The real retry timer
            // must continue to the other owner when the first owner's new worker cannot be created.
            assertThat(published.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(threadCreations.get()).isEqualTo(3);
            assertThat(resolutions.get()).isEqualTo(2);
            assertThat(routing
                .getInstalledVersionState()
                .contains(sharedKey.namespace(), sharedKey.code(), sharedKey.version()))
                .isTrue();
            assertThat(manager.snapshot().getInflightCount()).isZero();
            assertThat(manager.snapshot().getInflightAvailablePermits()).isOne();
        } finally {
            failFirst.countDown();
            manager.close();
            executor.shutdownNow();
            scheduler.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
            assertThat(scheduler.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    private static ProcessRef.Version key(String version) {
        return ProcessRef.version("default", "pending.submission", version);
    }

    private static AliasVersionDemand demand(String alias, ProcessRef.Version key) {
        return AliasVersionDemand.forAlias(key.namespace(), key.code(), alias, Set.of(key));
    }

    private static ProcessArtifact artifact(ProcessRef.Version key) {
        ProcessDefinition.Inline definition = ProcessDefinition.inline(ProcessModelType.TBBPM, key.code(), "<flow/>");
        return new ProcessArtifact(key, definition, ProcessArtifactDigest.compute(definition, Map.of()));
    }
}
