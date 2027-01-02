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

import com.alibaba.compileflow.deploy.protocol.RoutingStateKeys;
import com.alibaba.compileflow.deploy.protocol.RoutingStateCodec;
import com.alibaba.compileflow.deploy.protocol.RoutingStateUpdate;
import com.alibaba.compileflow.deploy.controlplane.outbox.RoutingStateDeliveryTarget;
import com.alibaba.compileflow.deploy.controlplane.RoutingStatePropagator;
import com.alibaba.compileflow.engine.ProcessRef;
import java.util.Objects;

/**
 * Converges an embedded Alias to the latest committed state on every outbox delivery.
 *
 * <p>After a restart, a delayed event may predate an already acknowledged retirement.
 * Only its identity and minimum revision are authoritative for this delivery.</p>
 *
 * @author yusu
 */
public final class LocalReadyRoutingStateDeliveryTarget implements RoutingStateDeliveryTarget {
    private final RoutingStatePropagator propagator;

    public LocalReadyRoutingStateDeliveryTarget(RoutingStatePropagator propagator) {
        this.propagator = Objects.requireNonNull(propagator, "propagator");
    }

    @Override
    public void deliver(String routingKey, String payload) {
        String key = Objects.requireNonNull(routingKey, "routingKey");
        RoutingStateUpdate update = RoutingStateCodec.parse(Objects.requireNonNull(payload, "payload"));
        if (update == null) {
            throw new IllegalArgumentException("Invalid routing-state payload for key " + key);
        }
        if (!RoutingStateKeys.matchesAliasState(key, update.getNamespace(), update.getCode(), update.getAlias())) {
            throw new IllegalArgumentException("Routing key and payload identity do not match: key=" + key);
        }
        ProcessRef.Alias alias = ProcessRef.alias(update.getNamespace(), update.getCode(), update.getAlias());
        propagator.propagate(alias, update.getAliasRevision());
    }
}
