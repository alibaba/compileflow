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
package com.alibaba.compileflow.deploy.spring.boot.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.alibaba.compileflow.deploy.api.ProcessDeploymentService;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifact;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifactDigest;
import com.alibaba.compileflow.deploy.api.error.DeploymentErrorCode;
import com.alibaba.compileflow.deploy.api.runtime.ProcessVersionRuntime;
import com.alibaba.compileflow.deploy.controlplane.outbox.RoutingOutboxDispatcher;
import com.alibaba.compileflow.deploy.runtime.DeploymentRuntime;
import com.alibaba.compileflow.deploy.runtime.observability.DeploymentRuntimeMetrics;
import com.alibaba.compileflow.deploy.runtime.routing.AuthorityRoutingStateSubscriber;
import com.alibaba.compileflow.deploy.runtime.routing.DesiredRoutingStateSubscriber;
import com.alibaba.compileflow.deploy.spi.projection.DeploymentProjectionStore;
import com.alibaba.compileflow.deploy.spi.store.DeployStore;
import com.alibaba.compileflow.deploy.spi.store.ProcessAliasRecord;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.spring.boot.autoconfigure.CompileFlowEngineAutoConfiguration;
import com.alibaba.compileflow.engine.spring.boot.autoconfigure.CompileFlowEnginePropertiesAutoConfiguration;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class AuthorityEngineRoutingStateTest {
    private static final ProcessRef.Alias ALIAS = ProcessRef.alias("default", "authority.routing", "production");
    private static final ProcessRef.Version V1 = ProcessRef.version(ALIAS.namespace(), ALIAS.code(), "v1");
    private static final ProcessRef.Version V2 = ProcessRef.version(ALIAS.namespace(), ALIAS.code(), "v2");

    @Test
    void twoWorkerNodesPollTheSameAuthorityAndRecoverWithoutProjectionOrRequestTimeReads() {
        DeployStore store = mock(DeployStore.class);
        when(store.routingDelivery()).thenReturn(DeployStore.RoutingDelivery.AUTHORITY_ONLY);
        when(store.find(V1)).thenReturn(Optional.of(artifact(V1)));
        when(store.find(V2)).thenReturn(Optional.of(artifact(V2)));
        AtomicBoolean unavailable = new AtomicBoolean();
        AtomicReference<ProcessAliasRecord> committed = new AtomicReference<>(route(V1, 1));
        when(store.findAliases(anyList())).thenAnswer(invocation -> {
            assertThat(invocation.<List<ProcessRef.Alias>>getArgument(0)).containsExactly(ALIAS);
            if (unavailable.get()) {
                throw new IllegalStateException("authority unavailable");
            }
            return List.of(committed.get());
        });

        workerRunner(store).run(first -> {
            assertThat(first)
                .hasNotFailed()
                .hasSingleBean(DeploymentRuntime.class)
                .hasSingleBean(ProcessVersionRuntime.class)
                .doesNotHaveBean(DeploymentProjectionStore.class)
                .doesNotHaveBean(ProcessDeploymentService.class)
                .doesNotHaveBean(RoutingOutboxDispatcher.class);
            assertThat(first.getBean(DesiredRoutingStateSubscriber.class)).isInstanceOf(
                    AuthorityRoutingStateSubscriber.class);
            workerRunner(store).run(second -> {
                assertThat(second).hasNotFailed();
                ProcessEngine left = first.getBean(ProcessEngine.class);
                ProcessEngine right = second.getBean(ProcessEngine.class);
                assertThat(left).isNotSameAs(right);
                awaitVersion(left, V1);
                awaitVersion(right, V1);

                unavailable.set(true);
                committed.set(route(V2, 2));
                DeploymentRuntimeMetrics firstMetrics = first.getBean(DeploymentRuntimeMetrics.class);
                DeploymentRuntimeMetrics secondMetrics = second.getBean(DeploymentRuntimeMetrics.class);
                Awaitility
                    .await()
                    .atMost(Duration.ofSeconds(5))
                    .until(() -> firstMetrics.getErrorCount(DeploymentErrorCode.STORAGE_ERROR) > 0
                            && secondMetrics.getErrorCount(DeploymentErrorCode.STORAGE_ERROR) > 0);
                assertVersion(left, V1);
                assertVersion(right, V1);

                unavailable.set(false);
                awaitVersion(left, V2);
                awaitVersion(right, V2);
                verify(store, never()).findAlias(anyString(), anyString(), anyString());
            });
        });
    }

    @Test
    void retiredRevisionRejectsNewCoreExecutionsAndReactivationUsesHigherRevision() {
        DeployStore store = mock(DeployStore.class);
        when(store.routingDelivery()).thenReturn(DeployStore.RoutingDelivery.AUTHORITY_ONLY);
        when(store.find(V1)).thenReturn(Optional.of(artifact(V1)));
        when(store.find(V2)).thenReturn(Optional.of(artifact(V2)));
        AtomicReference<ProcessAliasRecord> committed = new AtomicReference<>(route(V1, 1));
        when(store.findAliases(anyList())).thenAnswer(ignored -> List.of(committed.get()));
        workerRunner(store)
            .run(context -> {
                assertThat(context).hasNotFailed();
                ProcessEngine engine = context.getBean(ProcessEngine.class);
                awaitVersion(engine, V1);
                committed.set(ProcessAliasRecord
                    .builder()
                    .namespace(ALIAS.namespace())
                    .code(ALIAS.code())
                    .alias(ALIAS.alias())
                    .revision(2)
                    .updatedBy("test")
                    .updatedAt(2)
                    .build());
                Awaitility
                    .await()
                    .atMost(Duration.ofSeconds(5))
                    .until(() -> !engine.execute(ALIAS, Map.of()).isSuccess());
                committed.set(route(V1, 1));
                // The old revision may be read again but cannot restore admission.
                Awaitility
                    .await()
                    .during(Duration.ofMillis(200))
                    .atMost(Duration.ofSeconds(2))
                    .until(() -> !engine.execute(ALIAS, Map.of()).isSuccess());
                committed.set(route(V2, 3));
                awaitVersion(engine, V2);
            });
    }

    @Test
    void authorityWorkerRequiresMatchingStore() {
        DeployStore store = mock(DeployStore.class);
        when(store.routingDelivery()).thenReturn(DeployStore.RoutingDelivery.OUTBOX);
        workerRunner(store).run(context -> assertThat(context).hasFailed());
    }

    private static ApplicationContextRunner workerRunner(DeployStore store) {
        return new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(CompileFlowEnginePropertiesAutoConfiguration.class,
                    CompileFlowEngineAutoConfiguration.class, CompileFlowDeployPropertiesAutoConfiguration.class,
                    CompileFlowDeployStoreAutoConfiguration.class, CompileFlowDeployRoutingAutoConfiguration.class,
                    CompileFlowDeployRuntimeAutoConfiguration.class,
                    CompileFlowDeployControlPlaneAutoConfiguration.class, CompileFlowDeployOutboxAutoConfiguration.class))
            .withPropertyValues("compileflow.deploy.enabled=true", "compileflow.deploy.topology=AUTHORITY",
                    "compileflow.deploy.control-plane-enabled=false", "compileflow.deploy.runtime-worker-enabled=true",
                    "compileflow.deploy.routing.codes[0]=" + ALIAS.code(),
                    "compileflow.deploy.routing.poll-interval=25ms")
            .withBean(DeployStore.class, () -> store)
            .withBean(DeploymentRuntimeMetrics.class, DeploymentRuntimeMetrics::new);
    }

    private static void awaitVersion(ProcessEngine engine, ProcessRef.Version version) {
        Awaitility
            .await()
            .atMost(Duration.ofSeconds(10))
            .untilAsserted(() -> assertVersion(engine, version));
    }

    private static void assertVersion(ProcessEngine engine, ProcessRef.Version version) {
        var result = engine.execute(ALIAS, Map.of());
        assertThat(result.isSuccess()).isTrue();
        assertThat(result.getExecution().getProcessVersion()).isEqualTo(version);
    }

    private static ProcessArtifact artifact(ProcessRef.Version version) {
        ProcessDefinition.Inline definition = ProcessDefinition.inline(ProcessModelType.TBBPM, version.code(),
                "<bpm code=\"authority.routing\"><start id=\"start\"><transition to=\"end\"/></start><end id=\"end\"/></bpm>");
        return new ProcessArtifact(version, definition, ProcessArtifactDigest.compute(definition, Map.of()));
    }

    private static ProcessAliasRecord route(ProcessRef.Version version, long revision) {
        return ProcessAliasRecord
            .builder()
            .namespace(ALIAS.namespace())
            .code(ALIAS.code())
            .alias(ALIAS.alias())
            .stableVersion(version.version())
            .revision(revision)
            .updatedBy("test")
            .updatedAt(revision)
            .build();
    }
}
