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
import com.alibaba.compileflow.deploy.spring.boot.autoconfigure.routing.RoutingStateKeysBuilder;
import com.alibaba.compileflow.deploy.spring.boot.autoconfigure.properties.CompileFlowDeploymentProperties;
import com.alibaba.compileflow.deploy.spring.boot.autoconfigure.properties.DeploymentArtifactProperties;
import com.alibaba.compileflow.deploy.spring.boot.autoconfigure.properties.DeploymentRoutingProperties;
import com.alibaba.compileflow.deploy.spring.boot.autoconfigure.properties.ReconciliationProperties;
import java.time.Duration;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.bind.UnboundConfigurationPropertiesException;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class DeploymentConfigurationPropertiesTest {
    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(CompileFlowDeployPropertiesAutoConfiguration.class));

    @Test
    void shouldBindTypedDeploymentConfiguration() {
        contextRunner
            .withPropertyValues("compileflow.deploy.database.provider=MYSQL",
                    "compileflow.deploy.artifact.mode=PROJECTION_STORE",
                    "compileflow.deploy.artifact.max-definition-bytes=1024",
                    "compileflow.deploy.artifact.key-prefix=flows.artifact.",
                    "compileflow.deploy.artifact.operation-timeout=250ms",
                    "compileflow.deploy.runtime.failure-backoff=1s",
                    "compileflow.deploy.runtime.convergence-timeout=12s",
                    "compileflow.deploy.runtime.installation-concurrency=2",
                    "compileflow.deploy.routing.codes[0]=order.create",
                    "compileflow.deploy.routing.operation-timeout=3s", "compileflow.deploy.outbox.retention=0ms",
                    "compileflow.deploy.outbox.lease-duration=45s", "compileflow.deploy.outbox.retry.max-attempts=7",
                    "compileflow.deploy.outbox.retry.initial-delay=3s", "compileflow.deploy.outbox.retry.max-delay=30s",
                    "compileflow.deploy.reconciliation.mode=DETECT", "compileflow.deploy.reconciliation.interval=30s")
            .run(context -> {
                assertThat(context).hasNotFailed();
                CompileFlowDeploymentProperties deployment = context.getBean(CompileFlowDeploymentProperties.class);
                assertThat(deployment.isEnabled()).isFalse();
                assertThat(deployment.getTopology()).isEqualTo(CompileFlowDeploymentProperties.Topology.EMBEDDED);
                assertThat(deployment.isControlPlaneEnabled()).isTrue();
                assertThat(deployment.isRuntimeWorkerEnabled()).isFalse();
                assertThat(deployment.getDatabase().getProvider()).isEqualTo(
                        CompileFlowDeploymentProperties.Database.Provider.MYSQL);

                DeploymentArtifactProperties artifact = deployment.getArtifact();
                assertThat(artifact.getMode()).isEqualTo(DeploymentArtifactProperties.Mode.PROJECTION_STORE);
                assertThat(artifact.getMaxDefinitionBytes()).isEqualTo(1024);
                assertThat(artifact.getOperationTimeout()).isEqualTo(Duration.ofMillis(250));

                assertThat(deployment.getRuntime().getInstallationConcurrency()).isEqualTo(2);
                assertThat(deployment.getRuntime().getConvergenceTimeout()).isEqualTo(Duration.ofSeconds(12));
                assertThat(deployment.getRouting().hasSubscriptions()).isTrue();
                assertThat(deployment.getOutbox().getRetention()).isZero();
                assertThat(deployment.getOutbox().getLeaseDuration()).isEqualTo(Duration.ofSeconds(45));
                assertThat(deployment.getOutbox().getRetry().getMaxAttempts()).isEqualTo(7);
                assertThat(deployment.getOutbox().getRetry().getInitialDelay()).isEqualTo(Duration.ofSeconds(3));
                assertThat(deployment.getOutbox().getRetry().getMaxDelay()).isEqualTo(Duration.ofSeconds(30));
                assertThat(deployment.getReconciliation().getInterval()).isEqualTo(Duration.ofSeconds(30));
                assertThat(deployment.getReconciliation().getMode()).isEqualTo(ReconciliationProperties.Mode.DETECT);
            });
    }

    @Test
    void shouldRejectNonPositivePublicationSizeLimits() {
        for (int limit : new int[] {0, -1}) {
            contextRunner
                .withPropertyValues("compileflow.deploy.artifact.max-definition-bytes=" + limit)
                .run(context -> assertThat(context).hasFailed());
        }
    }

    @Test
    void shouldLeaveProviderUnsetAndRejectUnknownProvider() {
        contextRunner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(CompileFlowDeploymentProperties.class).getDatabase().getProvider()).isNull();
        });
        contextRunner
            .withPropertyValues("compileflow.deploy.database.provider=ORACLE")
            .run(context -> assertThat(context).hasFailed());
    }

    @ParameterizedTest
    @ValueSource(strings = {"unknown=true", "database.unknown=true", "artifact.unknown=true", "runtime.unknown=true",
            "routing.unknown=true", "outbox.unknown=true", "outbox.retry.unknown=true", "reconciliation.unknown=true",
            "unknown.branch.enabled=true", "routing.unknown[0]=value"})
    void shouldRejectUnknownDeploymentProperties(String property) {
        contextRunner
            .withPropertyValues("compileflow.deploy." + property)
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure()).hasRootCauseInstanceOf(
                        UnboundConfigurationPropertiesException.class);
            });
    }

    @Test
    void shouldRejectNonPortableDeploymentKeyPrefixes() {
        contextRunner
            .withPropertyValues("compileflow.deploy.artifact.key-prefix=flows/artifact/")
            .run(context -> assertThat(context).hasFailed());
        contextRunner
            .withPropertyValues("compileflow.deploy.routing.key-prefix=flows/routing/")
            .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void shouldRejectNonCanonicalOrDuplicateRoutingIdentifiers() {
        contextRunner
            .withPropertyValues("compileflow.deploy.routing.codes[0]=order.create",
                    "compileflow.deploy.routing.codes[1]=order.create")
            .run(context -> assertThat(context).hasFailed());
        contextRunner
            .withPropertyValues("compileflow.deploy.routing.aliases[0]=production/blue")
            .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void shouldRejectUnsafeDeploymentWorkBounds() {
        contextRunner
            .withPropertyValues("compileflow.deploy.runtime.installation-concurrency=257")
            .run(context -> assertThat(context).hasFailed());
        contextRunner
            .withPropertyValues("compileflow.deploy.outbox.dispatch-batch-size=1001")
            .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void shouldRejectOutboxRetryMaximumBelowInitialDelay() {
        contextRunner
            .withPropertyValues("compileflow.deploy.outbox.retry.max-delay=1s")
            .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void shouldRejectEmbeddedOutboxLeaseThatCannotFenceConvergence() {
        contextRunner
            .withPropertyValues("compileflow.deploy.enabled=true", "compileflow.deploy.outbox.lease-duration=30s",
                    "compileflow.deploy.runtime.convergence-timeout=30s")
            .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void shouldRejectDistributedOutboxLeaseThatCannotFenceProjectionStoreDelivery() {
        contextRunner
            .withPropertyValues("compileflow.deploy.enabled=true", "compileflow.deploy.topology=DISTRIBUTED",
                    "compileflow.deploy.outbox.lease-duration=5s", "compileflow.deploy.routing.operation-timeout=5s")
            .run(context -> assertThat(context).hasFailed());
    }

    @ParameterizedTest
    @ValueSource(strings = {"control-plane-enabled=false",
            "runtime-worker-enabled=true", "artifact.mode=PROJECTION_STORE"})
    void shouldRejectAuthorityTopologyWithProjectedOrMissingAuthorityRoles(String conflict) {
        contextRunner
            .withPropertyValues("compileflow.deploy.enabled=true", "compileflow.deploy.topology=AUTHORITY",
                    "compileflow.deploy." + conflict)
            .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void shouldAllowAuthorityRuntimeWorkerWithoutProjection() {
        contextRunner
            .withPropertyValues("compileflow.deploy.enabled=true", "compileflow.deploy.topology=AUTHORITY",
                    "compileflow.deploy.control-plane-enabled=false", "compileflow.deploy.runtime-worker-enabled=true",
                    "compileflow.deploy.routing.codes[0]=order.flow", "compileflow.deploy.routing.poll-interval=1s")
            .run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    void shouldRejectRuntimeOutsideDistributedTopology() {
        contextRunner
            .withPropertyValues("compileflow.deploy.enabled=true", "compileflow.deploy.topology=EMBEDDED",
                    "compileflow.deploy.runtime-worker-enabled=true")
            .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void shouldRejectRuntimeWorkerWithoutRoutingSubscriptionsDuringBinding() {
        contextRunner
            .withPropertyValues("compileflow.deploy.enabled=true", "compileflow.deploy.topology=DISTRIBUTED",
                    "compileflow.deploy.control-plane-enabled=false", "compileflow.deploy.runtime-worker-enabled=true")
            .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void shouldRejectEnabledDeploymentWithoutAProcessRole() {
        contextRunner
            .withPropertyValues("compileflow.deploy.enabled=true", "compileflow.deploy.topology=DISTRIBUTED",
                    "compileflow.deploy.control-plane-enabled=false", "compileflow.deploy.runtime-worker-enabled=false")
            .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void shouldRejectEmbeddedTopologyWithoutTheControlPlane() {
        contextRunner
            .withPropertyValues("compileflow.deploy.enabled=true", "compileflow.deploy.topology=EMBEDDED",
                    "compileflow.deploy.control-plane-enabled=false")
            .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void shouldRejectProjectionStoreArtifactModeInEmbeddedTopology() {
        contextRunner
            .withPropertyValues("compileflow.deploy.enabled=true", "compileflow.deploy.topology=EMBEDDED",
                    "compileflow.deploy.artifact.mode=PROJECTION_STORE")
            .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void shouldRejectSubMillisecondPositiveDuration() {
        contextRunner
            .withPropertyValues("compileflow.deploy.routing.operation-timeout=1000001ns")
            .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void shouldRejectDurationsThatOverflowMillisecondConsumers() {
        contextRunner
            .withPropertyValues("compileflow.deploy.runtime.failure-backoff=P106751991168D")
            .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void shouldRejectFailureBackoffThatCannotBackAMonotonicDeadline() {
        contextRunner
            .withPropertyValues("compileflow.deploy.runtime.failure-backoff=9223372036855ms")
            .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void shouldRejectNonPositiveRuntimeConvergenceTimeout() {
        contextRunner
            .withPropertyValues("compileflow.deploy.runtime.convergence-timeout=0ms")
            .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void shouldRejectNonPositiveRuntimeFailureBackoff() {
        contextRunner
            .withPropertyValues("compileflow.deploy.runtime.failure-backoff=0ms")
            .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void shouldRejectAnExplicitlyEmptyRoutingNamespaceList() {
        contextRunner
            .withPropertyValues("compileflow.deploy.routing.namespaces=")
            .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void shouldAllowCallersToDisableDerivedAliasSubscriptions() {
        DeploymentRoutingProperties routing = new DeploymentRoutingProperties("compileflow.deployment.",
                List.of("default"), List.of("order.create"), List.of(), Duration.ofSeconds(5), Duration.ofSeconds(5));

        assertThat(RoutingStateKeysBuilder.build(routing)).isEmpty();
        assertThat(routing.hasSubscriptions()).isFalse();
    }

    @ParameterizedTest
    @CsvSource({"100,100,1,true", "101,100,1,false", "100,100,2,false", "1,1,10000,true", "1,1,10001,false",
            "1,10001,0,true", "1,0,10001,true"})
    void shouldBoundTheDerivedRoutingSubscriptionCount(int namespaceCount, int codeCount, int aliasCount, boolean valid) {
        DeploymentRoutingProperties derived = new DeploymentRoutingProperties("compileflow.deployment.",
                IntStream
                    .range(0, namespaceCount)
                    .mapToObj(index -> "namespace" + index)
                    .toList(), IntStream
                    .range(0, codeCount)
                    .mapToObj(index -> "process" + index)
                    .toList(), IntStream
                    .range(0, aliasCount)
                    .mapToObj(index -> "alias" + index)
                    .toList(), Duration.ofSeconds(5), Duration.ofSeconds(5));

        assertThat(derived.isSubscriptionCardinalityValid()).isEqualTo(valid);
    }
}
