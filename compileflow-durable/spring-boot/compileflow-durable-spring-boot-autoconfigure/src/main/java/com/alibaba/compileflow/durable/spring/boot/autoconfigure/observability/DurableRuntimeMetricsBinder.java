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
package com.alibaba.compileflow.durable.spring.boot.autoconfigure.observability;

import com.alibaba.compileflow.durable.runtime.observability.DurableRuntimeMetrics.Operation;
import com.alibaba.compileflow.durable.runtime.observability.DurableRuntimeMetrics.Outcome;
import com.alibaba.compileflow.durable.runtime.observability.DurableRuntimeObservation;
import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.binder.MeterBinder;
import java.util.Collections;
import java.util.Objects;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Binds dependency-free Durable counters to Micrometer when it is available.
 *
 * @author yusu
 */
public final class DurableRuntimeMetricsBinder implements MeterBinder {
    private final DurableRuntimeObservation observation;
    private final String resourceDomain;
    private final Set<MeterRegistry> boundRegistries = Collections.newSetFromMap(new WeakHashMap<>());

    public DurableRuntimeMetricsBinder(DurableRuntimeObservation observation) {
        this(observation, "default");
    }

    /**
     * The Host selects a stable, low-cardinality domain for each independent engine.
     */
    public DurableRuntimeMetricsBinder(DurableRuntimeObservation observation, String resourceDomain) {
        this.observation = Objects.requireNonNull(observation, "observation");
        this.resourceDomain = Objects.requireNonNull(resourceDomain, "resourceDomain");
        if (!resourceDomain.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,63}")) {
            throw new IllegalArgumentException("resourceDomain must be a stable 1-64 character metric label");
        }
    }

    @Override
    public synchronized void bindTo(MeterRegistry registry) {
        Objects.requireNonNull(registry, "registry");
        if (boundRegistries.contains(registry)) {
            return;
        }
        synchronized (registry) {
            if (registry
                .getMeters()
                .stream()
                .anyMatch(meter -> meter.getId().getName().startsWith("compileflow.durable.")
                        && resourceDomain.equals(meter.getId().getTag("resource.domain")))) {
                throw new IllegalStateException("Durable metric resource domain is already bound: " + resourceDomain);
            }
            for (Operation operation : Operation.values()) {
                for (Outcome outcome : Outcome.values()) {
                    Tags tags =
                            Tags.of("resource.domain", resourceDomain, "operation", operation.tagValue(), "outcome",
                                    outcome.tagValue());
                    Meter counter = FunctionCounter
                        .builder("compileflow.durable.operations", observation, source -> source.count(operation,
                                outcome))
                        .description("Durable runtime operations by bounded operation and outcome")
                        .tags(tags)
                        .register(registry);
                    requireIdentity(counter, "compileflow.durable.operations", tags);
                }
            }
            Meter gauge = Gauge
                .builder("compileflow.durable.loaded.runtimes", observation,
                        DurableRuntimeObservation::loadedRuntimeCount)
                .description("Node-local disposable Durable process runtimes currently loaded")
                .tag("resource.domain", resourceDomain)
                .strongReference(true)
                .register(registry);
            requireIdentity(gauge, "compileflow.durable.loaded.runtimes", Tags.of("resource.domain", resourceDomain));
            boundRegistries.add(registry);
        }
    }

    private static void requireIdentity(Meter meter, String name, Tags requiredTags) {
        if (!name.equals(meter.getId().getName())
                || !meter.getId().getTags().containsAll(requiredTags.stream().toList())) {
            throw new IllegalStateException(
                    "Meter filters must preserve Durable metric names and bounded identity tags");
        }
    }
}
