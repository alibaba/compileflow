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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifact;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifactDigest;
import com.alibaba.compileflow.deploy.api.artifact.ProcessCallBinding;
import com.alibaba.compileflow.deploy.runtime.version.AliasVersionDemand;
import com.alibaba.compileflow.deploy.runtime.version.ProcessArtifactRuntimeLoader;
import com.alibaba.compileflow.deploy.runtime.version.VersionRuntimeManager;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.core.assembly.EngineAssembly;
import com.alibaba.compileflow.engine.core.routing.LocalRoutingState;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class LocalRoutingPublicationHandoffTest {
    private static final ProcessRef.Alias ALIAS = ProcessRef.alias("shop", "orders", "production");
    private static final ProcessRef.Version CHILD = ProcessRef.version("shop", "payment", "v1");

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void keepsPublishedRouteDuringSuccessorInstallationAndFailure(ProcessRuntimeMode mode) throws Exception {
        exerciseHandoff(mode, true, false);
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void skippedPublicationRetainsPreviousRoute(ProcessRuntimeMode mode) throws Exception {
        exerciseHandoff(mode, false, false);
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void publishedCanaryRetainsBothTargetsAndSharedDependencyUntilReplacement(ProcessRuntimeMode mode) throws Exception {
        exerciseHandoff(mode, true, true);
    }

    private static void exerciseHandoff(ProcessRuntimeMode mode, boolean published, boolean canary) throws Exception {
        LocalRoutingState routing = new LocalRoutingState();
        ProcessEngineConfig config = ProcessEngineConfig.builder().runtimeMode(mode).build();
        LinkedBlockingQueue<Runnable> installs = new LinkedBlockingQueue<>();
        ExecutorService worker = Executors.newSingleThreadExecutor();
        CountDownLatch paused = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        try (ProcessEngine engine = EngineAssembly.create(config, EngineAssembly.assemble(config, routing))) {
            ProcessArtifactRuntimeLoader loader = spy(new ProcessArtifactRuntimeLoader(engine));
            try (VersionRuntimeManager manager = VersionRuntimeManager.withOwnedRetryScheduler(LocalRoutingPublicationHandoffTest::resolve,
                    loader, installs::add, routing, Duration.ofHours(1), 4)) {
                LocalRoutingReconciler reconciler =
                        new LocalRoutingReconciler(pauseSecondPublication(manager, published, paused, resume), routing,
                                Set.of());
                CompletableFuture<Void> first = reconciler.apply(route(1, false));
                installs.remove().run();
                first.get(10, TimeUnit.SECONDS);
                CompletableFuture<Void> second = reconciler.apply(route(2, canary));
                if (canary) {
                    installs.remove().run();
                }
                var install = worker.submit(installs.remove());
                CompletableFuture<Void> third;
                try {
                    assertThat(paused.await(10, TimeUnit.SECONDS)).isTrue();
                    third = reconciler.apply(route(3, false));
                } finally {
                    resume.countDown();
                }
                // The installing thread's root reservation must be gone before checking ownership.
                install.get(10, TimeUnit.SECONDS);
                assertServing(engine, reconciler, routing, published, canary);
                assertThat(installs).hasSize(1);
                installs.remove().run();
                assertThatThrownBy(() -> third.get(10, TimeUnit.SECONDS)).hasRootCauseMessage("v3 unavailable");
                assertThat(second).isDone();
                assertThat(reconciler.snapshot().getFailedAliasCount()).isOne();
                assertServing(engine, reconciler, routing, published, canary);

                CompletableFuture<Void> replacement = reconciler.apply(route(4, false));
                installs.remove().run();
                replacement.get(10, TimeUnit.SECONDS);
                assertThat(engine.execute(ALIAS, Map.of()).getExecution().getProcessVersion().version()).isEqualTo("v4");
                assertThat(manager.snapshot().getRetainedRuntimeCount()).isOne();
                reconciler.apply(route(5, false)).get(10, TimeUnit.SECONDS);
                assertThat(routing.getAliasRouteState().resolve(ALIAS)).isEmpty();
                assertThat(manager.snapshot().getRetainedRuntimeCount()).isZero();
            }
            verify(loader).release("shop", "orders", "v1");
            verify(loader).release("shop", "orders", "v2");
            verify(loader).release("shop", "orders", "v4");
            verify(loader).release("shop", "payment", "v1");
            if (canary) {
                verify(loader).release("shop", "orders", "candidate");
            }
        } finally {
            worker.shutdownNow();
            assertThat(worker.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    private static VersionRuntimeManager pauseSecondPublication(VersionRuntimeManager manager, boolean published,
            CountDownLatch paused, CountDownLatch resume) {
        VersionRuntimeManager boundary = mock(VersionRuntimeManager.class);
        doAnswer(invocation -> {
            AliasVersionDemand demand = invocation.getArgument(0);
            BooleanSupplier publish = invocation.getArgument(1);
            if (!demand.getDemandedVersions().contains(ProcessRef.version("shop", "orders", "v2"))) {
                return manager.ensureInstalled(demand, publish);
            }
            return manager.ensureInstalled(demand, () -> {
                boolean visible = published && publish.getAsBoolean();
                paused.countDown();
                try {
                    assertThat(resume.await(10, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException failure) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(failure);
                }
                return published ? visible : publish.getAsBoolean();
            });
        }).when(boundary).ensureInstalled(any(), any());
        return boundary;
    }

    private static void assertServing(ProcessEngine engine, LocalRoutingReconciler reconciler, LocalRoutingState routing,
            boolean published, boolean canary) {
        var diagnostic = reconciler.snapshot().getAliases().get(0);
        assertThat(diagnostic.getDesiredRevision()).isEqualTo(3L);
        assertThat(diagnostic.getLocalReadyRevision()).isEqualTo(published ? 2L : 1L);
        Set<String> expected = canary ? Set.of("v2", "candidate") : Set.of(published ? "v2" : "v1");
        var execution = engine.execute(ALIAS, Map.of());
        assertThat(execution.isSuccess()).isTrue();
        assertThat(execution.getExecution().getProcessVersion().version()).isIn(expected);
        assertThat(routing.getInstalledVersionState().list("shop", "orders")).contains(expected);
        assertThat(routing.getInstalledVersionState().contains("shop", "payment", "v1")).isEqualTo(published);
        for (String version : expected) {
            assertThat(engine.execute(ProcessRef.version("shop", "orders", version), Map.of()).isSuccess()).isTrue();
        }
    }

    private static DesiredRoutingState route(int revision, boolean canary) {
        var builder = DesiredRoutingState
            .builder()
            .namespace("shop")
            .code("orders")
            .alias("production")
            .revision(revision)
            .updatedAt(revision)
            .actor("test");
        if (revision == 5) {
            return builder.deleted(true).build();
        }
        if (canary) {
            builder.candidateVersion("candidate").candidateWeightBps(2000);
        }
        return builder.stableVersion("v" + revision).build();
    }

    private static ProcessArtifact resolve(ProcessRef.Version ref) {
        if (ref.version().equals("v3")) {
            throw new IllegalStateException("v3 unavailable");
        }
        boolean parent = ref.version().equals("v2") || ref.version().equals("candidate");
        String body = parent
                ? "<start id=\"s\"><transition to=\"pay\"/></start><bpmCall id=\"pay\" code=\"payment\" "
                + "version=\"v1\"><transition to=\"e\"/></bpmCall>"
                : "<start id=\"s\"><transition to=\"e\"/></start>";
        var definition = ProcessDefinition.inline(ProcessModelType.TBBPM, ref.code(),
                "<bpm code=\"" + ref.code() + "\">" + body + "<end id=\"e\"/></bpm>");
        return new ProcessArtifact(ref, definition,
                ProcessArtifactDigest.compute(definition, parent ? Map.of("pay", CHILD) : Map.of()),
                parent ? List.of(new ProcessCallBinding("pay", CHILD)) : List.of());
    }
}
