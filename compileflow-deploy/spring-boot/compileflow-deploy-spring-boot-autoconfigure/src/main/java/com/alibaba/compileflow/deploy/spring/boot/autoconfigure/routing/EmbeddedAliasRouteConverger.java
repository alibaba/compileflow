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

import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.core.routing.AliasRouteConverger;
import com.alibaba.compileflow.deploy.spi.store.ProcessAliasStore;
import com.alibaba.compileflow.deploy.runtime.routing.LocalRoutingConvergence;
import com.alibaba.compileflow.deploy.runtime.routing.DesiredRoutingState;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;

/**
 * Converges an embedded authoritative alias through the node-local readiness pipeline.
 *
 * @author yusu
 */
public final class EmbeddedAliasRouteConverger implements AliasRouteConverger {
    private final ProcessAliasStore aliasRepository;
    private final LocalRoutingConvergence convergence;
    private final Duration convergenceTimeout;

    public EmbeddedAliasRouteConverger(ProcessAliasStore aliasRepository, LocalRoutingConvergence convergence,
            Duration convergenceTimeout) {
        this.aliasRepository = Objects.requireNonNull(aliasRepository, "aliasRepository");
        this.convergence = Objects.requireNonNull(convergence, "convergence");
        this.convergenceTimeout = Objects.requireNonNull(convergenceTimeout, "convergenceTimeout");
    }

    @Override
    public void converge(ProcessRef.Alias alias) {
        ProcessRef.Alias requested = Objects.requireNonNull(alias, "alias");
        convergence.resolveAndAwait(requested, () -> resolve(requested), convergenceTimeout);
    }

    public void convergeCommitted(ProcessRef.Alias alias, long committedRevision) {
        ProcessRef.Alias requested = Objects.requireNonNull(alias, "alias");
        if (committedRevision < 1) {
            throw new IllegalArgumentException("Committed alias revision must be positive");
        }
        convergence.resolveAndAwait(requested, () -> {
            DesiredRoutingState desired = resolve(requested)
                .orElseThrow(() -> new IllegalStateException("Committed rollout has no authoritative alias"));
            if (desired.getRevision() < committedRevision) {
                throw new IllegalStateException("Authoritative alias revision precedes the committed rollout");
            }
            return Optional.of(desired);
        }, convergenceTimeout);
    }

    private Optional<DesiredRoutingState> resolve(ProcessRef.Alias requested) {
        return aliasRepository
            .findAlias(requested.namespace(), requested.code(), requested.alias())
            .map(record -> {
                if (!requested.namespace().equals(record.getNamespace()) || !requested.code().equals(record.getCode())
                        || !requested.alias().equals(record.getAlias())) {
                    throw new IllegalStateException("Alias repository returned a different identity");
                }
                return DesiredRoutingState.from(record);
            });
    }
}
