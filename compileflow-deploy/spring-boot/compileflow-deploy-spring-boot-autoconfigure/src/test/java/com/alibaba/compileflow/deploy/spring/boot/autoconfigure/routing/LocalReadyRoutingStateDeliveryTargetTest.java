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

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import com.alibaba.compileflow.deploy.controlplane.RoutingStatePropagator;
import com.alibaba.compileflow.deploy.protocol.RoutingStateKeys;
import com.alibaba.compileflow.deploy.protocol.RoutingStateCodec;
import com.alibaba.compileflow.engine.ProcessRef;
import org.junit.jupiter.api.Test;

class LocalReadyRoutingStateDeliveryTargetTest {
    private static final ProcessRef.Alias ALIAS = ProcessRef.alias("default", "payment.flow", "production");
    private final RoutingStatePropagator propagator = mock(RoutingStatePropagator.class);
    private final LocalReadyRoutingStateDeliveryTarget target = new LocalReadyRoutingStateDeliveryTarget(propagator);

    private static String routingKey() {
        return RoutingStateKeys.aliasState("compileflow.deployment.", "default", "payment.flow", "production");
    }

    private static String payload() {
        return RoutingStateCodec.aliasStateJson("default", "payment.flow", "production", "v1", null, null, 42L, "test",
                1_800_000_000_000L);
    }

    @Test
    void usesTheDeliveryRevisionAsALowerBoundForAuthoritativeConvergence() {
        target.deliver(routingKey(), payload());
        verify(propagator).propagate(ALIAS, 42L);
    }

    @Test
    void propagatesConvergenceFailureToTheOutboxDispatcher() {
        IllegalStateException convergenceFailure = new IllegalStateException("runtime installation failed");
        doThrow(convergenceFailure).when(propagator).propagate(ALIAS, 42L);

        assertThatThrownBy(() -> target.deliver(routingKey(), payload())).isSameAs(convergenceFailure);
    }

    @Test
    void rejectsPayloadsWhoseIdentityDoesNotMatchTheOutboxKey() {
        assertThatThrownBy(() -> target.deliver(RoutingStateKeys.aliasState("compileflow.deployment.", "default",
                        "other.flow", "production"), payload()))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("identity do not match");
        verifyNoInteractions(propagator);
    }
}
