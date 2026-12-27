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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifact;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifactDigest;
import com.alibaba.compileflow.deploy.api.error.DeploymentErrorCode;
import com.alibaba.compileflow.deploy.api.runtime.ProcessVersionRuntime;
import com.alibaba.compileflow.deploy.api.runtime.VersionRuntimeLease;
import com.alibaba.compileflow.deploy.runtime.observability.DeploymentRuntimeMetrics;
import com.alibaba.compileflow.deploy.runtime.routing.DesiredRoutingState;
import com.alibaba.compileflow.deploy.runtime.routing.LocalRoutingReconciler;
import com.alibaba.compileflow.deploy.runtime.version.VersionRuntimeManager;
import com.alibaba.compileflow.deploy.spi.store.DeployStore;
import com.alibaba.compileflow.deploy.spi.store.ProcessAliasRecord;
import com.alibaba.compileflow.deploy.controlplane.RoutingStatePropagator;
import com.alibaba.compileflow.deploy.controlplane.outbox.RoutingStateDeliveryTarget;
import com.alibaba.compileflow.deploy.protocol.RoutingStateCodec;
import com.alibaba.compileflow.deploy.protocol.RoutingStateKeys;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessEngineFactory;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.spring.boot.autoconfigure.CompileFlowEngineAutoConfiguration;
import com.alibaba.compileflow.engine.spring.boot.autoconfigure.CompileFlowEnginePropertiesAutoConfiguration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

class EmbeddedEngineRoutingStateTest {
    private static final ProcessRef.Version VERSION = ProcessRef.version("default", "embedded.routing", "v1");
    private static final ProcessRef.Alias ALIAS = ProcessRef.alias("default", "embedded.routing", "production");

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void localReadyCompletionAdmitsTheInstalledVersionAndAlias(CapturedOutput output) {
        AtomicReference<VersionRuntimeManager> manager = new AtomicReference<>();
        AtomicReference<DeploymentRuntimeMetrics> metrics = new AtomicReference<>();
        embeddedRunner().run(context -> {
            assertThat(context).hasNotFailed();
            DesiredRoutingState desired = DesiredRoutingState
                .builder()
                .namespace(VERSION.namespace())
                .code(VERSION.code())
                .alias(ALIAS.alias())
                .stableVersion(VERSION.version())
                .revision(1)
                .actor("operator")
                .updatedAt(1)
                .build();
            context.getBean(LocalRoutingReconciler.class).apply(desired).get(10, TimeUnit.SECONDS);
            ProcessEngine engine = context.getBean(ProcessEngine.class);

            assertThat(engine.execute(VERSION, Map.of()).isSuccess()).isTrue();
            assertThat(engine.execute(ALIAS, Map.of()).isSuccess()).isTrue();
            manager.set(context.getBean(VersionRuntimeManager.class));
            metrics.set(context.getBean(DeploymentRuntimeMetrics.class));
            assertThat(manager.get().snapshot().getRetainedRuntimeCount()).isEqualTo(1);
            assertThat(metrics.get().getErrorCount(DeploymentErrorCode.INTERNAL_ERROR)).isZero();
        });

        assertThat(manager.get().snapshot().getRetainedRuntimeCount()).isZero();
        assertThat(manager.get().snapshot().getPendingReleaseVersions()).isEmpty();
        assertThat(metrics.get().getErrorCount(DeploymentErrorCode.INTERNAL_ERROR)).isZero();
        assertThat(output.getAll())
            .doesNotContain("Process runtime ownership release failed", "Runtime ownership release failed during close");
    }

    @Test
    void publicRuntimeApiExecutesAnUnroutedVersionWithoutChangingAlias() {
        embeddedRunner().run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(ProcessVersionRuntime.class);
            ProcessEngine engine = context.getBean(ProcessEngine.class);
            ProcessVersionRuntime runtime = context.getBean(ProcessVersionRuntime.class);
            assertThat(runtime).isSameAs(context.getBean(VersionRuntimeManager.class));
            assertThat(engine.execute(VERSION, Map.of()).isSuccess()).isFalse();

            try (VersionRuntimeLease lease = runtime.acquireInstallation(VERSION).get(10, TimeUnit.SECONDS)) {
                assertThat(lease).isNotNull();
                assertThat(engine.execute(VERSION, Map.of()).isSuccess()).isTrue();
                assertThat(engine.execute(ALIAS, Map.of()).isSuccess()).isFalse();
            }
            assertThat(context.getBean(VersionRuntimeManager.class).snapshot().getDemandedVersions()).isEmpty();
        });
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void delayedDeliveryCannotReactivateARetiredAliasAfterRestart(boolean readBeforeDelivery) {
        embeddedRunner()
            .run(context -> {
                DeployStore store = context.getBean(DeployStore.class);
                when(store.findAlias(ALIAS.namespace(), ALIAS.code(), ALIAS.alias())).thenReturn(Optional.of(
                        aliasRecord(null, 2)));
                ProcessEngine engine = context.getBean(ProcessEngine.class);
                if (readBeforeDelivery) {
                    assertThat(engine.execute(ALIAS, Map.of()).isSuccess()).isFalse();
                }
                // The old activation lost its acknowledgement. A fresh node has no memory of revision 2.
                RoutingStateDeliveryTarget target = context.getBean(RoutingStateDeliveryTarget.class);
                String key = RoutingStateKeys.aliasState("test.", ALIAS.namespace(), ALIAS.code(), ALIAS.alias());
                target.deliver(key,
                        RoutingStateCodec.aliasStateJson(ALIAS.namespace(), ALIAS.code(), ALIAS.alias(),
                                VERSION.version(), null, null, 1L, "operator", 1L));
                assertThat(engine.execute(ALIAS, Map.of()).isSuccess()).isFalse();
                assertThat(context.getBean(VersionRuntimeManager.class).snapshot().getRetainedRuntimeCount()).isZero();
                // A redelivered retirement likewise cannot mask a newer activation.
                when(store.findAlias(ALIAS.namespace(), ALIAS.code(), ALIAS.alias()))
                    .thenReturn(Optional.of(aliasRecord(VERSION.version(), 3)));
                target.deliver(key,
                        RoutingStateCodec.aliasTombstoneJson(ALIAS.namespace(), ALIAS.code(), ALIAS.alias(), 2L,
                                "operator", 2L));
                assertThat(engine.execute(ALIAS, Map.of()).isSuccess()).isTrue();
            });
    }

    @Test
    void retirementConvergesBeforeReturnAndDoesNotReleaseAnExplicitVersionLease() {
        embeddedRunner()
            .run(context -> {
                assertThat(context).hasNotFailed();
                DeployStore store = context.getBean(DeployStore.class);
                RoutingStatePropagator propagator = context.getBean(RoutingStatePropagator.class);
                ProcessEngine engine = context.getBean(ProcessEngine.class);
                ProcessVersionRuntime runtime = context.getBean(ProcessVersionRuntime.class);
                AtomicReference<ProcessAliasRecord> committed = new AtomicReference<>(aliasRecord(VERSION.version(), 1));
                when(store.findAlias(ALIAS.namespace(), ALIAS.code(), ALIAS.alias()))
                    .thenAnswer(invocation -> Optional.of(committed.get()));

                propagator.propagate(ALIAS, 1);
                assertThat(engine.execute(ALIAS, Map.of()).isSuccess()).isTrue();
                try (VersionRuntimeLease lease = runtime.acquireInstallation(VERSION).get(10, TimeUnit.SECONDS)) {
                    assertThat(lease).isNotNull();
                    committed.set(aliasRecord(null, 2));
                    propagator.propagate(ALIAS, 2);
                    assertThat(engine.execute(ALIAS, Map.of()).isSuccess()).isFalse();
                    assertThat(engine.execute(VERSION, Map.of()).isSuccess()).isTrue();

                    committed.set(aliasRecord(VERSION.version(), 3));
                    // A replay of the retirement receipt must converge the latest authority, not resurrect revision 2.
                    propagator.propagate(ALIAS, 2);
                    assertThat(engine.execute(ALIAS, Map.of()).isSuccess()).isTrue();
                }
            });
    }

    private static ProcessAliasRecord aliasRecord(String stableVersion, long revision) {
        return ProcessAliasRecord
            .builder()
            .namespace(ALIAS.namespace())
            .code(ALIAS.code())
            .alias(ALIAS.alias())
            .stableVersion(stableVersion)
            .revision(revision)
            .updatedBy("operator")
            .updatedAt(revision)
            .build();
    }

    @Test
    void aSeparatelyCreatedEngineFailsBeforeReportingLocalReady() {
        embeddedRunner()
            .withUserConfiguration(PublicFactoryEngineConfiguration.class)
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure())
                    .hasRootCauseInstanceOf(IllegalStateException.class)
                    .hasStackTraceContaining(
                            "Runtime installation and execution must share the same installed-version state");
            });
    }

    @Test
    void anApplicationEngineWithoutDeployRetainsOrdinaryExecution() {
        engineRunner()
            .withUserConfiguration(PublicFactoryEngineConfiguration.class)
            .run(context -> {
                assertThat(context).hasNotFailed();
                ProcessEngine engine = context.getBean(ProcessEngine.class);
                assertThat(engine.execute(definition(), Map.of()).isSuccess()).isTrue();
            });
    }

    @Configuration(proxyBeanMethods = false)
    static class PublicFactoryEngineConfiguration {
        @Bean
        ProcessEngine applicationProcessEngine(ProcessEngineConfig config) {
            return ProcessEngineFactory.create(config);
        }
    }

    private static ApplicationContextRunner engineRunner() {
        return new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(CompileFlowEnginePropertiesAutoConfiguration.class,
                    CompileFlowEngineAutoConfiguration.class));
    }

    private static ApplicationContextRunner embeddedRunner() {
        ProcessDefinition.Inline definition = definition();
        ProcessArtifact artifact =
                new ProcessArtifact(VERSION, definition, ProcessArtifactDigest.compute(definition, Map.of()));
        DeployStore store = mock(DeployStore.class);
        when(store.find(VERSION)).thenReturn(Optional.of(artifact));
        return engineRunner()
            .withConfiguration(AutoConfigurations.of(CompileFlowDeployPropertiesAutoConfiguration.class,
                    CompileFlowDeployRoutingAutoConfiguration.class,
                    CompileFlowEmbeddedDeploymentRuntimeAutoConfiguration.class))
            .withPropertyValues("compileflow.deploy.enabled=true", "compileflow.deploy.artifact.mode=SOURCE")
            .withBean(DeployStore.class, () -> store)
            .withBean(DeploymentRuntimeMetrics.class, DeploymentRuntimeMetrics::new);
    }

    private static ProcessDefinition.Inline definition() {
        return ProcessDefinition.inline(ProcessModelType.TBBPM, VERSION.code(),
                "<bpm code=\"embedded.routing\"><start id=\"start\"><transition to=\"end\"/></start><end id=\"end\"/></bpm>");
    }
}
