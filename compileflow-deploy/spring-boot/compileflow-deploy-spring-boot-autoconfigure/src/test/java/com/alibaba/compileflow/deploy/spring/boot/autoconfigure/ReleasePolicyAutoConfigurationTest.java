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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.alibaba.compileflow.deploy.api.ProcessDeploymentService;
import com.alibaba.compileflow.deploy.api.command.CreateRolloutCommand;
import com.alibaba.compileflow.deploy.api.command.PublishProcessVersionCommand;
import com.alibaba.compileflow.deploy.api.error.DeploymentException;
import com.alibaba.compileflow.deploy.controlplane.ReleaseGraph;
import com.alibaba.compileflow.deploy.controlplane.ReleasePolicy;
import com.alibaba.compileflow.deploy.spi.store.DeployStore;
import com.alibaba.compileflow.deploy.spi.store.ProcessVersionRecord;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessEngineFactory;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class ReleasePolicyAutoConfigurationTest {
    private final DeployStore store = mock(DeployStore.class);

    private ApplicationContextRunner controlPlane() {
        when(store.routingDelivery()).thenReturn(DeployStore.RoutingDelivery.AUTHORITY_ONLY);
        when(store.currentTimeMillis()).thenReturn(1L);
        return new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(CompileFlowDeployPropertiesAutoConfiguration.class,
                    CompileFlowDeployStoreAutoConfiguration.class, CompileFlowDeploymentMetricsAutoConfiguration.class,
                    CompileFlowDeployControlPlaneAutoConfiguration.class))
            .withPropertyValues("compileflow.deploy.enabled=true", "compileflow.deploy.topology=AUTHORITY")
            .withBean(DeployStore.class, () -> store)
            .withBean(ProcessEngine.class, () -> ProcessEngineFactory.create(ProcessEngineConfig.defaults()));
    }

    @Test
    void refusesAMissingRequiredPolicyOrMultipleCandidatesEvenWithPrimary() {
        controlPlane()
            .withPropertyValues("compileflow.deploy.require-release-policy=true")
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure())
                    .hasRootCauseMessage("compileflow.deploy.require-release-policy=true requires a ReleasePolicy bean");
            });
        controlPlane()
            .withBean("one", ReleasePolicy.class, () -> graph -> true, definition -> definition.setPrimary(true))
            .withBean("two", ReleasePolicy.class, () -> graph -> false)
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure())
                    .hasRootCauseMessage("Multiple ReleasePolicy beans found. Combine them in one host ReleasePolicy.");
            });
    }

    @Test
    void theSameOptionalHostPolicyChecksPreviewPublicationAndSourceRollout() {
        var ref = ProcessRef.version("tenant", "order", "v1");
        var definition = ProcessDefinition.inline(ProcessModelType.TBBPM, ref.code(),
                "<bpm code=\"order\"><start id=\"s\"><transition to=\"e\"/></start><end id=\"e\"/></bpm>");
        var request = new PublishProcessVersionCommand(ref, definition, "alice", Map.of());
        List<ReleaseGraph> checks = new ArrayList<>();
        ReleasePolicy policy = graph -> {
            checks.add(graph);
            return checks.size() == 2;
        };
        when(store.save(any(ProcessVersionRecord.class))).thenAnswer(invocation -> {
            ProcessVersionRecord published = invocation.getArgument(0);
            when(store.find(ref.namespace(), ref.code(), ref.version())).thenReturn(Optional.of(published));
            return published;
        });
        controlPlane()
            .withBean(ReleasePolicy.class, () -> policy)
            .run(context -> {
                assertThat(context).hasNotFailed();
                var service = context.getBean(ProcessDeploymentService.class);
                assertThatThrownBy(() -> service.previewPublication(request))
                    .isInstanceOf(DeploymentException.class)
                    .hasMessageContaining("Release policy rejected");
                verify(store, never()).save(any(ProcessVersionRecord.class));
                var published = service.publish(request);
                var rollout = CreateRolloutCommand
                    .allAtOnce(ProcessRef.alias("tenant", "order", "production"), ref, 0L)
                    .idempotencyKey("deploy")
                    .actor("alice")
                    .build();
                assertThatThrownBy(() -> service.createRollout(rollout))
                    .isInstanceOf(DeploymentException.class)
                    .hasMessageContaining("Release policy rejected");
                verify(store, never()).create(any());
                assertThat(checks).hasSize(3).allSatisfy(graph -> {
                    assertThat(graph.root()).isEqualTo(ref);
                    assertThat(graph.artifacts())
                        .singleElement()
                        .satisfies(artifact -> assertThat(artifact.getArtifactDigest())
                            .isEqualTo(published.getArtifactDigest()));
                });
            });
    }
}
