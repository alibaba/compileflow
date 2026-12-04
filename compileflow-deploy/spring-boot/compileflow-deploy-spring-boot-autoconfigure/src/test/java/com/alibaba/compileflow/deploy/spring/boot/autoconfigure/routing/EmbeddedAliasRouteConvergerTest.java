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
package com.alibaba.compileflow.deploy.spring.boot.autoconfigure.routing;

import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifactDigest;
import com.alibaba.compileflow.engine.core.runtime.call.ProcessCallGraphPreparer;
import com.alibaba.compileflow.engine.ProcessModelType;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.spi.routing.AliasTargeting;
import com.alibaba.compileflow.deploy.runtime.routing.DesiredRoutingState;
import com.alibaba.compileflow.engine.core.routing.LocalRoutingState;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifact;
import com.alibaba.compileflow.deploy.api.error.DeploymentErrorCode;
import com.alibaba.compileflow.deploy.api.error.DeploymentException;
import com.alibaba.compileflow.deploy.spi.store.ProcessAliasRecord;
import com.alibaba.compileflow.deploy.spi.store.ProcessAliasStore;
import com.alibaba.compileflow.deploy.runtime.routing.LocalRoutingReconciler;
import com.alibaba.compileflow.deploy.runtime.routing.LocalRoutingConvergence;
import com.alibaba.compileflow.deploy.runtime.version.ProcessArtifactRuntimeLoader;
import com.alibaba.compileflow.deploy.runtime.artifact.ProcessArtifactResolver;
import com.alibaba.compileflow.deploy.runtime.version.VersionRuntimeManager;
import java.time.Duration;
import java.util.Optional;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class EmbeddedAliasRouteConvergerTest {
    private static final String NAMESPACE = "default";
    private static final String CODE = "order.embedded";
    private static final String ALIAS = "production";
    private static final String VERSION = "v1";

    private static ProcessAliasRecord aliasRecord() {
        return ProcessAliasRecord
            .builder()
            .namespace(NAMESPACE)
            .code(CODE)
            .alias(ALIAS)
            .stableVersion(VERSION)
            .revision(1L)
            .updatedBy("test")
            .updatedAt(1L)
            .build();
    }

    @Test
    void preservesTargetingWhenConvergingAnAuthoritativeCanary() {
        ProcessAliasStore repository = mock(ProcessAliasStore.class);
        AliasTargeting targeting = new AliasTargeting("tenant-policy", Map.of("tenant", "tenant-a"));
        ProcessAliasRecord record = ProcessAliasRecord
            .builder()
            .namespace(NAMESPACE)
            .code(CODE)
            .alias(ALIAS)
            .stableVersion(VERSION)
            .candidateVersion("v2")
            .candidateWeightBps(2_500)
            .targeting(targeting)
            .revision(2L)
            .updatedBy("test")
            .updatedAt(2L)
            .build();
        when(repository.findAlias(NAMESPACE, CODE, ALIAS)).thenReturn(Optional.of(record));
        LocalRoutingReconciler applier = mock(LocalRoutingReconciler.class);
        when(applier.apply(any())).thenReturn(CompletableFuture.completedFuture(null));
        Duration timeout = Duration.ofSeconds(2);

        try (LocalRoutingConvergence convergence = new LocalRoutingConvergence(applier, 1)) {
            new EmbeddedAliasRouteConverger(repository, convergence, timeout)
                .convergeCommitted(ProcessRef.alias(NAMESPACE, CODE, ALIAS), 1L);
        }

        ArgumentCaptor<DesiredRoutingState> state = ArgumentCaptor.forClass(DesiredRoutingState.class);
        verify(applier).apply(state.capture());
        assertThat(state.getValue().getTargeting()).isEqualTo(targeting);
        assertThat(state.getValue().getCandidateWeightBps()).isEqualTo(2_500);
        assertThat(state.getValue().getRevision()).isEqualTo(2L);
    }

    @Test
    void committedConvergenceRejectsStaleAndMissingAuthority() {
        ProcessAliasStore repository = mock(ProcessAliasStore.class);
        when(repository.findAlias(NAMESPACE, CODE, ALIAS)).thenReturn(Optional.of(aliasRecord())).thenReturn(Optional.empty());
        LocalRoutingReconciler applier = mock(LocalRoutingReconciler.class);
        ProcessRef.Alias ref = ProcessRef.alias(NAMESPACE, CODE, ALIAS);
        try (LocalRoutingConvergence convergence = new LocalRoutingConvergence(applier, 1)) {
            EmbeddedAliasRouteConverger handler =
                    new EmbeddedAliasRouteConverger(repository, convergence, Duration.ofSeconds(2));
            assertThatThrownBy(() -> handler.convergeCommitted(ref, 2L))
                .isInstanceOfSatisfying(DeploymentException.class, failure -> assertThat(failure.getErrorCode())
                    .isEqualTo(DeploymentErrorCode.CONVERGENCE_FAILED));
            assertThatThrownBy(() -> handler.convergeCommitted(ref, 1L))
                .isInstanceOfSatisfying(DeploymentException.class, failure -> assertThat(failure.getErrorCode())
                    .isEqualTo(DeploymentErrorCode.CONVERGENCE_FAILED));
            verifyNoInteractions(applier);
        }
    }

    @Test
    void aliasCacheMissWaitsForLocalReadyConvergence() throws Exception {
        ProcessAliasStore repository = mock(ProcessAliasStore.class);
        when(repository.findAlias(NAMESPACE, CODE, ALIAS)).thenReturn(Optional.of(aliasRecord()));

        LocalRoutingState localRoutingState = new LocalRoutingState();
        ProcessArtifactRuntimeLoader loader = mock(ProcessArtifactRuntimeLoader.class);
        when(loader.graphLimits()).thenReturn(new ProcessCallGraphPreparer.Limits(32, 128));
        CountDownLatch loadStarted = new CountDownLatch(1);
        CountDownLatch releaseLoad = new CountDownLatch(1);
        doAnswer(invocation -> {
            loadStarted.countDown();
            assertThat(releaseLoad.await(2, TimeUnit.SECONDS)).isTrue();
            return null;
        }).when(loader).load(any(ProcessArtifact.class));
        when(loader.release(NAMESPACE, CODE, VERSION)).thenReturn(ProcessArtifactRuntimeLoader.ReleaseResult.REMOVED);
        ProcessArtifactResolver resolver =
                key -> {
            ProcessDefinition.Inline definition =
                    ProcessDefinition.inline(ProcessModelType.TBBPM, key.code(), "<definitions/>");
            return new ProcessArtifact(key, definition, ProcessArtifactDigest.compute(definition, Map.of()));
        };

        ExecutorService versionRuntimeExecutor = Executors.newSingleThreadExecutor();
        ExecutorService callerExecutor = Executors.newSingleThreadExecutor();
        VersionRuntimeManager manager = VersionRuntimeManager.withOwnedRetryScheduler(resolver, loader,
                versionRuntimeExecutor, localRoutingState, Duration.ofMinutes(1), 1_000);
        LocalRoutingReconciler applier = new LocalRoutingReconciler(manager, localRoutingState, Set.of());
        try (LocalRoutingConvergence convergence = new LocalRoutingConvergence(applier, 1)) {
            EmbeddedAliasRouteConverger handler =
                    new EmbeddedAliasRouteConverger(repository, convergence, Duration.ofSeconds(2));
            Future<?> miss = callerExecutor.submit(() -> handler.converge(ProcessRef.alias(NAMESPACE, CODE, ALIAS)));

            assertThat(loadStarted.await(1, TimeUnit.SECONDS)).isTrue();
            assertThat(miss.isDone()).isFalse();
            assertThat(localRoutingState.getAliasRouteState().resolve(NAMESPACE, CODE, ALIAS)).isEmpty();

            releaseLoad.countDown();

            miss.get(2, TimeUnit.SECONDS);
            assertThat(localRoutingState.getAliasRouteState().resolve(NAMESPACE, CODE, ALIAS))
                .hasValueSatisfying(route -> assertThat(route.stableVersion().version()).isEqualTo(VERSION));
            assertThat(localRoutingState.getInstalledVersionState().contains(NAMESPACE, CODE, VERSION)).isTrue();
        } finally {
            releaseLoad.countDown();
            try {
                manager.close();
            } finally {
                versionRuntimeExecutor.shutdownNow();
                callerExecutor.shutdownNow();
            }
        }
        verify(loader).release(NAMESPACE, CODE, VERSION);
    }
}
