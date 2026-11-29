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
package com.alibaba.compileflow.deploy.controlplane.outbox;

/**
 * Delivers a committed routing-state projection.
 *
 * <p>Implementations must be idempotent because outbox delivery is at least once.
 *
 * @author yusu
 */
@FunctionalInterface
public interface RoutingStateDeliveryTarget {
    /**
     * Delivers one routing-state payload.
     *
     * @param routingKey stable routing-state key
     * @param payload    committed routing-state JSON
     * @throws Exception when delivery did not complete and must be retried
     */
    void deliver(String routingKey, String payload) throws Exception;
}
