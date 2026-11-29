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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import com.alibaba.compileflow.deploy.protocol.RoutingStateKeys;
import com.alibaba.compileflow.deploy.protocol.RoutingStateCodec;
import com.alibaba.compileflow.deploy.runtime.routing.LocalRoutingConvergence;
import com.alibaba.compileflow.deploy.runtime.routing.DesiredRoutingState;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class LocalReadyRoutingStateDeliveryTargetTest {
    private static final Duration CONVERGENCE_TIMEOUT = Duration.ofSeconds(12);

    private static String routingKey() {
        return RoutingStateKeys.aliasState("compileflow.deployment.", "default", "payment.flow", "production");
    }

    private static String payload() {
        return RoutingStateCodec.aliasStateJson("default", "payment.flow", "production", "v1", null, null, 1L, "test",
                1_800_000_000_000L);
    }

    @Test
    void waitsForLocalReadinessBeforeDeliverySucceeds() {
        LocalRoutingConvergence applier = mock(LocalRoutingConvergence.class);
        LocalReadyRoutingStateDeliveryTarget target =
                new LocalReadyRoutingStateDeliveryTarget(applier, CONVERGENCE_TIMEOUT);

        target.deliver(routingKey(), payload());

        ArgumentCaptor<DesiredRoutingState> delivered = ArgumentCaptor.forClass(DesiredRoutingState.class);
        verify(applier).applyAndAwait(delivered.capture(), eq(CONVERGENCE_TIMEOUT));
        DesiredRoutingState state = delivered.getValue();
        assertThat(state.getNamespace()).isEqualTo("default");
        assertThat(state.getCode()).isEqualTo("payment.flow");
        assertThat(state.getAlias()).isEqualTo("production");
        assertThat(state.getStableVersion()).isEqualTo("v1");
        assertThat(state.getRevision()).isEqualTo(1L);
        assertThat(state.isDeleted()).isFalse();
    }

    @Test
    void propagatesConvergenceFailureToTheOutboxDispatcher() {
        LocalRoutingConvergence applier = mock(LocalRoutingConvergence.class);
        IllegalStateException convergenceFailure = new IllegalStateException("runtime installation failed");
        doThrow(convergenceFailure).when(applier).applyAndAwait(any(DesiredRoutingState.class), any(Duration.class));
        LocalReadyRoutingStateDeliveryTarget target =
                new LocalReadyRoutingStateDeliveryTarget(applier, CONVERGENCE_TIMEOUT);

        assertThatThrownBy(() -> target.deliver(routingKey(), payload())).isSameAs(convergenceFailure);
    }

    @Test
    void rejectsPayloadsWhoseIdentityDoesNotMatchTheOutboxKey() {
        LocalRoutingConvergence applier = mock(LocalRoutingConvergence.class);
        LocalReadyRoutingStateDeliveryTarget target =
                new LocalReadyRoutingStateDeliveryTarget(applier, CONVERGENCE_TIMEOUT);

        assertThatThrownBy(() -> target.deliver(RoutingStateKeys.aliasState("compileflow.deployment.", "default",
                        "other.flow", "production"), payload()))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("identity do not match");
        verifyNoInteractions(applier);
    }
}
