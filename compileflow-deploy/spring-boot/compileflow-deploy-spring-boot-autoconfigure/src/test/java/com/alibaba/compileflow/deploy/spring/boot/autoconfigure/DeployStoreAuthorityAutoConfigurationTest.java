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
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import com.alibaba.compileflow.deploy.api.ProcessDeploymentService;
import com.alibaba.compileflow.deploy.controlplane.observability.DeploymentOperationMetrics;
import com.alibaba.compileflow.deploy.controlplane.outbox.RoutingOutboxAdminService;
import com.alibaba.compileflow.deploy.controlplane.outbox.RoutingOutboxDispatcher;
import com.alibaba.compileflow.deploy.controlplane.outbox.RoutingOutboxScheduler;
import com.alibaba.compileflow.deploy.controlplane.validation.ProcessPublicationValidator;
import com.alibaba.compileflow.deploy.spi.projection.DeploymentProjectionStore;
import com.alibaba.compileflow.deploy.spi.store.DeployStore;
import com.alibaba.compileflow.deploy.spi.store.ProcessAliasStore;
import com.alibaba.compileflow.deploy.spi.store.ProcessVersionStore;
import com.alibaba.compileflow.deploy.spi.store.RolloutStore;
import com.alibaba.compileflow.deploy.spi.store.RoutingOutboxStore;
import com.alibaba.compileflow.engine.ProcessRef;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class DeployStoreAuthorityAutoConfigurationTest {
    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(CompileFlowDeployPropertiesAutoConfiguration.class,
                CompileFlowDeployStoreAutoConfiguration.class, CompileFlowDeployOutboxAutoConfiguration.class,
                CompileFlowDeployControlPlaneAutoConfiguration.class))
        .withPropertyValues("compileflow.deploy.enabled=true", "compileflow.deploy.outbox.retention=0ms",
                "compileflow.deploy.reconciliation.mode=DISABLED")
        .withBean(DeploymentOperationMetrics.class, DeploymentOperationMetrics::new)
        .withBean(ProcessPublicationValidator.class, () -> mock(ProcessPublicationValidator.class));

    @Test
    void authorityQueriesUseTheCompleteStoreWhenOtherFacetsArePrimary() {
        DeployStore store = mock(DeployStore.class);
        when(store.routingDelivery()).thenReturn(DeployStore.RoutingDelivery.AUTHORITY_ONLY);
        when(store.countProcessesWithLiveAliases("orders")).thenReturn(3L);
        ProcessVersionStore foreignVersions = mock(ProcessVersionStore.class);
        ProcessAliasStore foreignAliases = mock(ProcessAliasStore.class);
        when(foreignAliases.countProcessesWithLiveAliases("orders")).thenReturn(99L);
        RolloutStore foreignRollouts = mock(RolloutStore.class);

        contextRunner
            .withPropertyValues("compileflow.deploy.topology=AUTHORITY")
            .withBean(DeployStore.class, () -> store)
            .withBean("foreignVersions", ProcessVersionStore.class, () -> foreignVersions, definition -> definition.setPrimary(
                    true))
            .withBean("foreignAliases", ProcessAliasStore.class, () -> foreignAliases, definition -> definition.setPrimary(
                    true))
            .withBean("foreignRollouts", RolloutStore.class, () -> foreignRollouts, definition -> definition.setPrimary(
                    true))
            .run(context -> {
                assertThat(context).hasNotFailed().hasSingleBean(ProcessDeploymentService.class);
                ProcessDeploymentService service = context.getBean(ProcessDeploymentService.class);
                ProcessRef.Version version = ProcessRef.version("orders", "order.process", "v1");
                ProcessRef.Alias alias = ProcessRef.alias("orders", "order.process", "production");

                assertThat(service.getVersion(version)).isEmpty();
                assertThat(service.getAlias(alias)).isEmpty();
                assertThat(service.getRollout("rollout-1")).isEmpty();
                assertThat(service.countProcessesWithLiveAliases("orders")).isEqualTo(3L);

                verify(store).find(version.namespace(), version.code(), version.version());
                verify(store).findAlias(alias.namespace(), alias.code(), alias.alias());
                verify(store).find("rollout-1");
                verifyNoInteractions(foreignVersions, foreignAliases, foreignRollouts);
            });
    }

    @Test
    void outboxRecoveryAndDispatchUseTheCompleteStoreWhenAnotherOutboxIsPrimary() {
        DeployStore store = mock(DeployStore.class);
        when(store.routingDelivery()).thenReturn(DeployStore.RoutingDelivery.OUTBOX);
        when(store.requeueFailed()).thenReturn(3);
        when(store.claimPending(eq(1), anyString(), anyLong())).thenReturn(List.of());
        RoutingOutboxStore foreignOutbox = mock(RoutingOutboxStore.class);
        when(foreignOutbox.requeueFailed()).thenReturn(99);

        contextRunner
            .withPropertyValues("compileflow.deploy.topology=DISTRIBUTED", "compileflow.deploy.artifact.mode=SOURCE",
                    "compileflow.deploy.runtime-worker-enabled=false")
            .withBean(DeployStore.class, () -> store)
            .withBean("foreignOutbox", RoutingOutboxStore.class, () -> foreignOutbox, definition -> definition.setPrimary(
                    true))
            .withBean(DeploymentProjectionStore.class, () -> mock(DeploymentProjectionStore.class))
            .withBean(RoutingOutboxScheduler.class, () -> mock(RoutingOutboxScheduler.class))
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context.getBean(RoutingOutboxAdminService.class).requeueDeadLetters()).isEqualTo(3);
                assertThat(context.getBean(RoutingOutboxDispatcher.class).dispatch().claimed()).isZero();

                verify(store).requeueFailed();
                verify(store).claimPending(eq(1), anyString(), anyLong());
                verifyNoInteractions(foreignOutbox);
            });
    }
}
