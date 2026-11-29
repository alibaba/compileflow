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
package com.alibaba.compileflow.engine.spring.boot.autoconfigure.observability;

import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.core.DefaultProcessEngine;
import com.alibaba.compileflow.engine.core.concurrent.ProcessExecutorMetrics;
import com.alibaba.compileflow.engine.core.event.ProcessEventDeliveryMetrics;
import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.binder.MeterBinder;
import java.util.Collections;
import java.util.Objects;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.ToDoubleFunction;

/**
 * Binds engine-scoped configuration/executors and JVM-wide event-delivery counters.
 *
 * @author yusu
 */
public class CompileFlowMetricsBinder implements MeterBinder {
    private static final String METRIC_PREFIX = "compileflow.engine.";
    private final ProcessEngine engine;
    private final Tags tags;
    private final String resourceDomain;
    private final Set<MeterRegistry> boundRegistries = Collections.newSetFromMap(new WeakHashMap<>());

    public CompileFlowMetricsBinder(ProcessEngine engine) {
        this(engine, "default");
    }

    /**
     * The Host selects a stable, low-cardinality domain for each independent engine.
     */
    public CompileFlowMetricsBinder(ProcessEngine engine, String resourceDomain) {
        this.engine = Objects.requireNonNull(engine, "engine");
        this.resourceDomain = Objects.requireNonNull(resourceDomain, "resourceDomain");
        if (!resourceDomain.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,63}")) {
            throw new IllegalArgumentException("resourceDomain must be a stable 1-64 character metric label");
        }
        this.tags = Tags.of("resource.domain", resourceDomain);
    }

    private void bindConfiguration(MeterRegistry registry, ProcessEngineConfig config) {
        gauge(registry, METRIC_PREFIX + "executor.runtime.load.max.concurrency", config, c -> c
            .getExecutorConfig()
            .getRuntimeLoadMaxConcurrency());

        gauge(registry, METRIC_PREFIX + "executor.runtime.load.max.pending", config, c -> c
            .getExecutorConfig()
            .getRuntimeLoadMaxPending());

        gauge(registry, METRIC_PREFIX + "executor.action.timeout.max.concurrency", config, c -> c
            .getExecutorConfig()
            .getActionTimeoutMaxConcurrency());

        gauge(registry, METRIC_PREFIX + "executor.action.timeout.max.pending", config, c -> c
            .getExecutorConfig()
            .getActionTimeoutMaxPending());

        gauge(registry, METRIC_PREFIX + "executor.parallel.coordinator.max.concurrency", config, c -> c
            .getExecutorConfig()
            .getParallelCoordinatorMaxConcurrency());
        gauge(registry, METRIC_PREFIX + "executor.parallel.coordinator.max.pending", config, c -> c
            .getExecutorConfig()
            .getParallelCoordinatorMaxPending());

        gauge(registry, METRIC_PREFIX + "executor.event.delivery.max.concurrency", config, c -> c
            .getObservabilityConfig()
            .getEventDeliveryMaxConcurrency());

        gauge(registry, METRIC_PREFIX + "executor.event.delivery.max.pending", config, c -> c
            .getObservabilityConfig()
            .getEventDeliveryMaxPending());
    }

    @Override
    public synchronized void bindTo(MeterRegistry registry) {
        Objects.requireNonNull(registry, "registry");
        if (boundRegistries.contains(registry)) {
            return;
        }
        synchronized (registry) {
            if (engine instanceof DefaultProcessEngine defaultEngine) {
                if (registry
                    .getMeters()
                    .stream()
                    .anyMatch(meter -> meter.getId().getName().startsWith(METRIC_PREFIX + "executor.")
                            && resourceDomain.equals(meter.getId().getTag("resource.domain")))) {
                    throw new IllegalStateException("Engine metric resource domain is already bound: " + resourceDomain);
                }
                bindConfiguration(registry, defaultEngine.getConfiguration());
                bindExecutor(registry, "runtime.load", defaultEngine.getRuntimeLoadMetrics());
                bindExecutor(registry, "action.timeout", defaultEngine.getActionTimeoutMetrics());
                bindExecutor(registry, "event.delivery", defaultEngine.getEventDeliveryMetrics());
                bindExecutor(registry, "parallel.coordinator", defaultEngine.getParallelCoordinatorMetrics());
            }
            FunctionCounter
                .builder(METRIC_PREFIX + "events.dropped", ProcessEventDeliveryMetrics.global(),
                        ProcessEventDeliveryMetrics::droppedCount)
                .description(
                        "JVM-wide asynchronous lifecycle event deliveries rejected by executors or affected by context propagation failures")
                .register(registry);
            boundRegistries.add(registry);
        }
    }

    private void bindExecutor(MeterRegistry registry, String name, ProcessExecutorMetrics metrics) {
        String prefix = METRIC_PREFIX + "executor." + name;
        gauge(registry, prefix + ".active", metrics, ProcessExecutorMetrics::activeCount);
        gauge(registry, prefix + ".pending", metrics, ProcessExecutorMetrics::pendingCount);
        Meter counter = FunctionCounter
            .builder(prefix + ".rejected", metrics, ProcessExecutorMetrics::rejectedCount)
            .tags(tags)
            .description("Rejected submissions to this engine-owned executor, including saturation and shutdown")
            .register(registry);
        requireIdentity(counter, prefix + ".rejected");
    }

    private <T> void gauge(MeterRegistry registry, String name, T source, ToDoubleFunction<T> value) {
        requireIdentity(Gauge.builder(name, source, value).tags(tags).register(registry), name);
    }

    private void requireIdentity(Meter meter, String name) {
        if (!name.equals(meter.getId().getName()) || !resourceDomain.equals(meter.getId().getTag("resource.domain"))) {
            throw new IllegalStateException("Meter filters must preserve engine metric names and resource.domain");
        }
    }
}
