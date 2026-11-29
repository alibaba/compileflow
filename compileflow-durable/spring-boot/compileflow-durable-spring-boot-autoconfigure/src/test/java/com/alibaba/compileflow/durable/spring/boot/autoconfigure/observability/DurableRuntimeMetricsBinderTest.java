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

import static org.assertj.core.api.Assertions.assertThat;
import com.alibaba.compileflow.durable.runtime.observability.DurableRuntimeMetrics;
import com.alibaba.compileflow.durable.runtime.observability.DurableRuntimeMetrics.Operation;
import com.alibaba.compileflow.durable.runtime.observability.DurableRuntimeMetrics.Outcome;
import com.alibaba.compileflow.durable.runtime.observability.DurableRuntimeObservation;
import com.alibaba.compileflow.durable.runtime.process.InMemoryDurableProcessRuntimeCache;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.config.MeterFilter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import java.util.List;

class DurableRuntimeMetricsBinderTest {
    @Test
    void bindsOnlyBoundedOperationalDimensions() {
        DurableRuntimeMetrics metrics = new DurableRuntimeMetrics();
        metrics.record(Operation.EFFECT_DISPATCH, Outcome.UNKNOWN);
        var registry = new SimpleMeterRegistry();
        try {
            new DurableRuntimeMetricsBinder(observation(metrics)).bindTo(registry);

            assertThat(registry
                .find("compileflow.durable.operations")
                .tags("operation", "effect_dispatch", "outcome", "unknown")
                .functionCounter()
                .count())
                .isOne();
            assertThat(registry.find("compileflow.durable.loaded.runtimes").gauge().value()).isZero();
            assertThat(registry.getMeters())
                .allSatisfy(meter -> assertThat(meter.getId().getTags())
                    .allSatisfy(tag -> assertThat(tag.getKey()).isIn("resource.domain", "operation", "outcome")));
        } finally {
            registry.close();
        }
    }

    @Test
    void resultEvidenceReceiptsAreExportedWithoutImplyingBusinessCompletionOrReview() {
        DurableRuntimeMetrics metrics = new DurableRuntimeMetrics();
        metrics.record(Operation.EFFECT_DISPATCH, Outcome.RESULT_RETAINED);
        metrics.record(Operation.EFFECT_RECONCILE, Outcome.RESULT_DIFFERENT);
        var registry = new SimpleMeterRegistry();
        try {
            new DurableRuntimeMetricsBinder(observation(metrics)).bindTo(registry);

            assertThat(registry
                .get("compileflow.durable.operations")
                .tags("operation", "effect_dispatch", "outcome", "result_retained")
                .functionCounter()
                .count())
                .isOne();
            assertThat(registry
                .get("compileflow.durable.operations")
                .tags("operation", "effect_reconcile", "outcome", "result_different")
                .functionCounter()
                .count())
                .isOne();
            assertThat(registry
                .get("compileflow.durable.operations")
                .tags("operation", "effect_dispatch", "outcome", "success")
                .functionCounter()
                .count())
                .isZero();
            assertThat(registry
                .get("compileflow.durable.operations")
                .tags("operation", "effect_reconcile", "outcome", "review_required")
                .functionCounter()
                .count())
                .isZero();
        } finally {
            registry.close();
        }
    }

    @Test
    void independentSourcesRemainDistinctAndDuplicateDomainIsRejected() {
        var registry = new SimpleMeterRegistry();
        var firstMetrics = new DurableRuntimeMetrics();
        var secondMetrics = new DurableRuntimeMetrics();
        var first = observation(firstMetrics);
        var second = observation(secondMetrics);
        try {
            var one = new DurableRuntimeMetricsBinder(first, "interactive");
            var two = new DurableRuntimeMetricsBinder(second, "background");
            one.bindTo(registry);
            two.bindTo(registry);
            one.bindTo(registry);
            firstMetrics.record(Operation.TURN, Outcome.SUCCESS, 2);
            secondMetrics.record(Operation.TURN, Outcome.SUCCESS, 7);
            assertThat(registry
                .get("compileflow.durable.operations")
                .tags("resource.domain", "interactive", "operation", "turn", "outcome", "success")
                .functionCounter()
                .count())
                .isEqualTo(2);
            assertThat(registry
                .get("compileflow.durable.operations")
                .tags("resource.domain", "background", "operation", "turn", "outcome", "success")
                .functionCounter()
                .count())
                .isEqualTo(7);
            int meterCount = registry.getMeters().size();
            Assertions
                .assertThatThrownBy(() -> new DurableRuntimeMetricsBinder(second, "interactive").bindTo(registry))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("already bound");
            assertThat(registry.getMeters()).hasSize(meterCount);
        } finally {
            registry.close();
        }
    }

    @Test
    void filtersCannotCollapseMetricIdentity() {
        for (String tag : List.of("resource.domain", "operation", "outcome")) {
            var registry = new SimpleMeterRegistry();
            try {
                registry.config().meterFilter(MeterFilter.ignoreTags(tag));
                Assertions
                    .assertThatThrownBy(() -> new DurableRuntimeMetricsBinder(observation(new DurableRuntimeMetrics()),
                            "interactive")
                        .bindTo(registry))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("must preserve");
            } finally {
                registry.close();
            }
        }
        var registry = new SimpleMeterRegistry();
        try {
            registry.config().meterFilter(new MeterFilter() {
                @Override
                public Meter.Id map(Meter.Id id) {
                    return id.withName("renamed." + id.getName());
                }
            });
            Assertions
                .assertThatThrownBy(() -> new DurableRuntimeMetricsBinder(observation(new DurableRuntimeMetrics()))
                    .bindTo(registry))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("must preserve");
        } finally {
            registry.close();
        }
    }

    @Test
    void denyingTheGaugeDoesNotHideAnExistingCounterSource() {
        var registry = new SimpleMeterRegistry();
        try {
            registry.config().meterFilter(MeterFilter.deny(id -> id
                .getName()
                .equals("compileflow.durable.loaded.runtimes")));
            var metrics = new DurableRuntimeMetrics();
            metrics.record(Operation.TURN, Outcome.SUCCESS, 2);
            new DurableRuntimeMetricsBinder(observation(metrics)).bindTo(registry);
            Assertions
                .assertThatThrownBy(() -> new DurableRuntimeMetricsBinder(observation(new DurableRuntimeMetrics()))
                    .bindTo(registry))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("already bound");
            assertThat(registry
                .get("compileflow.durable.operations")
                .tags("operation", "turn", "outcome", "success")
                .functionCounter()
                .count())
                .isEqualTo(2);
        } finally {
            registry.close();
        }
    }

    @Test
    void commonTagsAndExplicitMetricDenialRemainSupported() {
        var registry = new SimpleMeterRegistry();
        try {
            registry.config().commonTags("service", "test");
            new DurableRuntimeMetricsBinder(observation(new DurableRuntimeMetrics())).bindTo(registry);
            assertThat(registry.getMeters()).allSatisfy(meter -> assertThat(meter.getId().getTag("service"))
                .isEqualTo("test"));
        } finally {
            registry.close();
        }
        var denied = new SimpleMeterRegistry();
        try {
            denied.config().meterFilter(MeterFilter.deny());
            new DurableRuntimeMetricsBinder(observation(new DurableRuntimeMetrics())).bindTo(denied);
            new DurableRuntimeMetricsBinder(observation(new DurableRuntimeMetrics())).bindTo(denied);
            assertThat(denied.getMeters()).isEmpty();
        } finally {
            denied.close();
        }
    }

    private static DurableRuntimeObservation observation(DurableRuntimeMetrics metrics) {
        return new DurableRuntimeObservation(Mockito.mock(DurableStore.class), new InMemoryDurableProcessRuntimeCache(),
                null, null, metrics, false);
    }
}
